/*
 * Wire
 * Copyright (C) 2024 Wire Swiss GmbH
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see http://www.gnu.org/licenses/.
 */

package com.wire.android.ui.calling.incoming

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.wire.android.di.CurrentAccount
import com.wire.android.di.metro.WireAssistedViewModelBinding
import com.wire.android.notification.CallNotificationManager
import com.wire.android.services.ServicesManager
import com.wire.android.ui.calling.CallingManualViewModelFactoryGroup
import com.wire.android.ui.common.ActionsViewModel
import com.wire.kalium.logic.data.call.CallStatus
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.call.usecase.AnswerCallType
import com.wire.kalium.logic.feature.call.usecase.AnswerCallUseCase
import com.wire.kalium.logic.feature.call.usecase.EndCallUseCase
import com.wire.kalium.logic.feature.call.usecase.GetIncomingCallsUseCase
import com.wire.kalium.logic.feature.call.usecase.MuteCallUseCase
import com.wire.kalium.logic.feature.call.usecase.ObserveEstablishedCallsUseCase
import com.wire.kalium.logic.feature.call.usecase.RejectCallUseCase
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch

@Suppress("LongParameterList")
@WireAssistedViewModelBinding(CallingManualViewModelFactoryGroup::class)
class IncomingCallViewModel @AssistedInject constructor(
    @Assisted val conversationId: ConversationId,
    @CurrentAccount val currentAccount: UserId,
    private var callNotificationManager: CallNotificationManager,
    private val incomingCalls: GetIncomingCallsUseCase,
    private val rejectCall: RejectCallUseCase,
    private val acceptCall: AnswerCallUseCase,
    private val muteCall: MuteCallUseCase,
    private val observeEstablishedCalls: ObserveEstablishedCallsUseCase,
    private val endCall: EndCallUseCase,
    private val servicesManager: ServicesManager,
) : ActionsViewModel<IncomingCallViewActions>() {
    @AssistedFactory
    interface Factory {
        fun create(conversationId: ConversationId): IncomingCallViewModel
    }

    private lateinit var observeIncomingCallJob: Job
    private var isAnswering = false
    private var nextAttemptId = 1L
    /** Bumped when the attempt is replaced or dropped, so an accept already in flight stops. */
    private var acceptGeneration = 0
    private val permissionTickets = mutableMapOf<PendingPermission, AcceptAttempt>()
    private val observeEstablishedCallSharedFlow = MutableSharedFlow<ConversationId?>(replay = 1)

    var incomingCallState by mutableStateOf(IncomingCallState())
        private set

    /** The one open attempt. Null after cancel, decline, the call ending, or a new call instance. */
    internal var acceptAttempt by mutableStateOf<AcceptAttempt?>(null)
        private set

    init {
        viewModelScope.launch {
            observeIncomingCallJob = launch {
                observeIncomingCall()
            }
            launch {
                observeEstablishedCall()
            }
        }
    }

    private fun observeEstablishedCall() = viewModelScope.launch {
        observeEstablishedCalls()
            .distinctUntilChanged()
            .collect { calls ->
                // ANSWERED is "connecting", not an ongoing call. A stale ANSWERED row from a
                // previous attempt would otherwise show JoinAnyway and swallow Accept.
                observeEstablishedCallSharedFlow.emit(
                    calls.firstOrNull { it.status == CallStatus.ESTABLISHED }?.conversationId
                )
            }
    }

    private suspend fun observeIncomingCall() {
        incomingCalls().distinctUntilChanged().collect { calls ->
            calls.find { call -> call.conversationId == conversationId }.also { call ->
                if (call == null) {
                    discardAttempt()
                    incomingCallState =
                        incomingCallState.copy(flowState = IncomingCallState.FlowState.CallClosed)
                } else {
                    onVisibleCall(call.callInstanceId)
                }
            }
        }
    }

    fun declineCall() {
        discardAttempt()
        viewModelScope.launch {
            observeIncomingCallJob.cancel()
            callNotificationManager.hideIncomingCallNotification(currentAccount.toString(), conversationId.toString())
            incomingCallState = incomingCallState.copy(flowState = IncomingCallState.FlowState.CallClosed)
            launch { rejectCall(conversationId = conversationId) }
            sendAction(IncomingCallViewActions.RejectedCall(conversationId))
        }
    }

    private fun showJoinCallAnywayDialog() {
        incomingCallState = incomingCallState.copy(shouldShowJoinCallAnywayDialog = true)
    }

    fun dismissJoinCallAnywayDialog() {
        incomingCallState = incomingCallState.copy(shouldShowJoinCallAnywayDialog = false)
    }

    /** The user left “Trotzdem beitreten”. The choice does not apply to a later accept. */
    fun cancelJoinCallAnyway() {
        discardAttempt()
        dismissJoinCallAnywayDialog()
    }

    /**
     * Opens the one attempt. A new choice replaces the previous one completely.
     * [explicit] false is the four-button accept: audio keeps the one-argument use case.
     */
    internal fun beginAttempt(
        callInstanceId: String,
        media: AcceptMedia,
        explicit: Boolean,
        awaitingCamera: Boolean = false,
    ): AcceptAttempt {
        acceptGeneration += 1
        val attempt = AcceptAttempt(
            callInstanceId = callInstanceId,
            attemptId = nextAttemptId++,
            media = media,
            explicit = explicit,
            awaitingCamera = awaitingCamera,
        )
        acceptAttempt = attempt
        return attempt
    }

    /** The screen reports the call it is showing. A different instance drops the open attempt. */
    fun onVisibleCall(callInstanceId: String) {
        val attempt = acceptAttempt ?: return
        if (
            attempt.callInstanceId.isNotEmpty() &&
            callInstanceId.isNotEmpty() &&
            attempt.callInstanceId != callInstanceId
        ) {
            discardAttempt()
        }
    }

    /**
     * Binds the system dialog to this attempt.
     * The previous dialog of another permission keeps its own ticket, so its callback still
     * carries the attempt that launched it.
     */
    internal fun noteLaunch(permission: PendingPermission): AcceptAttempt? {
        if (permission == PendingPermission.NONE) return null
        val current = acceptAttempt ?: return null
        val launched = current.copy(pendingPermission = permission)
        acceptAttempt = launched
        permissionTickets[permission] = launched
        return launched
    }

    /** The attempt a callback for [permission] must present. Null when that dialog was never launched. */
    internal fun ticket(permission: PendingPermission): AcceptAttempt? = permissionTickets[permission]

    /**
     * Applies a permission or unlock result only when [callInstanceId] and [attemptId] are the open attempt
     * and [permission] is the step that attempt is waiting for.
     */
    internal fun onPermissionResult(
        callInstanceId: String,
        attemptId: Long,
        permission: PendingPermission,
        granted: Boolean,
    ): PermissionDelivery {
        val current = acceptAttempt
        if (!permissionResultApplies(current, callInstanceId, attemptId, permission)) {
            return PermissionDelivery.Ignored
        }
        acceptAttempt = current?.copy(pendingPermission = PendingPermission.NONE)
        if (!granted) {
            return when (permission) {
                PendingPermission.CAMERA -> {
                    acceptAttempt = acceptAttempt?.copy(
                        media = AcceptMedia.AUDIO,
                        explicit = true,
                        awaitingCamera = false,
                    )
                    PermissionDelivery.CameraDeniedAnswerAudio
                }
                PendingPermission.MIC -> PermissionDelivery.MicrophoneDenied
                PendingPermission.UNLOCK -> {
                    discardAttempt()
                    PermissionDelivery.Ignored
                }
                PendingPermission.NONE -> PermissionDelivery.Ignored
            }
        }
        return when (permission) {
            PendingPermission.CAMERA -> {
                acceptAttempt = acceptAttempt?.copy(
                    media = AcceptMedia.VIDEO,
                    explicit = true,
                    awaitingCamera = false,
                )
                PermissionDelivery.ProceedToMicrophone
            }
            PendingPermission.UNLOCK -> PermissionDelivery.Unlocked
            PendingPermission.MIC -> {
                acceptMatching(callInstanceId, attemptId)
                PermissionDelivery.Accepted
            }
            PendingPermission.NONE -> PermissionDelivery.Ignored
        }
    }

    /** The camera is already allowed, so “Mit Video” no longer waits for the camera dialog. */
    fun onCameraAlreadyGranted() {
        val current = acceptAttempt ?: return
        acceptAttempt = current.copy(
            media = AcceptMedia.VIDEO,
            explicit = true,
            awaitingCamera = false,
            pendingPermission = PendingPermission.NONE,
        )
    }

    /** Drops the open attempt. In-flight permission callbacks no longer match. */
    fun discardAttempt() {
        if (acceptAttempt == null && permissionTickets.isEmpty()) return
        acceptGeneration += 1
        acceptAttempt = null
        permissionTickets.clear()
    }

    fun acceptCallAnyway() {
        val generation = acceptGeneration
        viewModelScope.launch {
            observeEstablishedCallSharedFlow.firstOrNull()?.let {
                endCall(it)
                // we need to update mute state to false, so if the user re-join the call te mic will will be muted
                muteCall(it, false)
                delay(DELAY_END_CALL)
            }
            if (generation != acceptGeneration) return@launch
            acceptCall()
        }
    }

    fun acceptCall(type: AnswerCallType? = null) {
        val generation = acceptGeneration
        val chosen = type ?: acceptAttempt?.answerType()
        viewModelScope.launch {
            if (isAnswering || incomingCallState.flowState is IncomingCallState.FlowState.CallClosed) return@launch
            if (generation != acceptGeneration) return@launch
            val establishedCall = observeEstablishedCallSharedFlow.first()
            if (isAnswering || incomingCallState.flowState is IncomingCallState.FlowState.CallClosed) return@launch
            if (generation != acceptGeneration) return@launch
            if (establishedCall != null) {
                showJoinCallAnywayDialog()
            } else {
                isAnswering = true
                dismissJoinCallAnywayDialog()
                observeIncomingCallJob.cancel()

                // Foreground service with the microphone type must run before the media starts, otherwise
                // Android silences the microphone when the user leaves the app during the first seconds.
                servicesManager.startCallServiceForAnswering(currentAccount, conversationId)
                callNotificationManager.markIncomingCallAnswered(currentAccount, conversationId)
                if (chosen == null) {
                    acceptCall(conversationId = conversationId)
                } else {
                    acceptCall(conversationId = conversationId, type = chosen)
                }
                incomingCallState = incomingCallState.copy(
                    flowState = IncomingCallState.FlowState.CallAccepted(conversationId)
                )
            }
        }
    }

    private fun acceptMatching(callInstanceId: String, attemptId: Long) {
        val attempt = acceptAttempt
        if (attempt == null || attempt.callInstanceId != callInstanceId || attempt.attemptId != attemptId) return
        acceptCall()
    }

    fun bringBackNotificationIfNeeded() {
        viewModelScope.launch {
            if (isAnswering || incomingCallState.flowState !is IncomingCallState.FlowState.Default) return@launch
            callNotificationManager.bringBackIncomingCallNotification(currentAccount.toString(), conversationId.toString())
        }
    }

    companion object {
        const val DELAY_END_CALL = 200L
    }
}

sealed interface IncomingCallViewActions {
    data class RejectedCall(val conversationId: ConversationId) : IncomingCallViewActions
}
