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

import com.wire.kalium.logic.feature.call.usecase.CancelCameraOnConnectUseCase
import com.wire.kalium.logic.feature.call.usecase.RequestCameraOnConnectUseCase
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
    private val requestCameraOnConnect: RequestCameraOnConnectUseCase,
    private val cancelCameraOnConnect: CancelCameraOnConnectUseCase,
) : ActionsViewModel<IncomingCallViewActions>() {
    @AssistedFactory
    interface Factory {
        fun create(conversationId: ConversationId): IncomingCallViewModel
    }

    private lateinit var observeIncomingCallJob: Job
    private var isAnswering = false
    /** How the next accept treats the camera; the camera itself follows only after connecting (R9e). */
    private var acceptMode = AcceptMode.Default
    /** The call attempt the user tapped on; a later attempt in the same conversation never gets this choice. */
    private var acceptAttemptId = ""
    /** The attempt that is ringing right now, from the incoming calls. */
    private var ringingAttemptId = ""
    private val observeEstablishedCallSharedFlow = MutableSharedFlow<ConversationId?>(replay = 1)

    var incomingCallState by mutableStateOf(IncomingCallState())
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
            calls.find { call -> call.conversationId == conversationId }.also {
                if (it != null) ringingAttemptId = it.attemptId
                if (it == null) {
                    incomingCallState =
                        incomingCallState.copy(flowState = IncomingCallState.FlowState.CallClosed)
                }
            }
        }
    }

    /** Called at the tap, before permission dialogs, unlocking or JoinAnyway. */
    fun setAcceptMode(mode: AcceptMode, attemptId: String) {
        acceptMode = mode
        acceptAttemptId = attemptId
    }

    fun declineCall() {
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

    fun acceptCallAnyway() {
        viewModelScope.launch {
            observeEstablishedCallSharedFlow.firstOrNull()?.let {
                endCall(it)
                // we need to update mute state to false, so if the user re-join the call te mic will will be muted
                muteCall(it, false)
                delay(DELAY_END_CALL)
            }
            acceptCall()
        }
    }

    fun acceptCall() {
        viewModelScope.launch {
            if (isAnswering || incomingCallState.flowState is IncomingCallState.FlowState.CallClosed) return@launch
            val establishedCall = observeEstablishedCallSharedFlow.first()
            if (isAnswering || incomingCallState.flowState is IncomingCallState.FlowState.CallClosed) return@launch
            if (acceptAttemptId.isNotEmpty() && acceptAttemptId != ringingAttemptId) {
                // The tapped call was replaced while a dialog was open: do not answer the new one with this tap.
                dismissJoinCallAnywayDialog()
                return@launch
            }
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
                // Stored on this call only; the camera follows once it is connected (R9e).
                when (acceptMode) {
                    AcceptMode.WithVideo -> requestCameraOnConnect(conversationId, acceptAttemptId)
                    AcceptMode.AudioOnly -> cancelCameraOnConnect(conversationId)
                    AcceptMode.Default -> Unit // keeps a camera choice made with the camera button
                }
                acceptCall(conversationId = conversationId)
                incomingCallState = incomingCallState.copy(
                    flowState = IncomingCallState.FlowState.CallAccepted(conversationId)
                )
            }
        }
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

/** "Annehmen" (audio sheet, keeps a camera-button choice), "Nur Audio" (drops it), "Mit Video" (sets it). */
enum class AcceptMode { Default, AudioOnly, WithVideo }
