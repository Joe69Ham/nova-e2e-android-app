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
import com.wire.android.ui.calling.common.NovaCallEndKind
import com.wire.android.ui.calling.common.NovaCallEndState
import com.wire.android.ui.calling.common.novaCallEndForIncoming
import com.wire.android.ui.calling.common.novaCallEndWithdrawn
import com.wire.android.ui.common.ActionsViewModel
import com.wire.android.util.CurrentTimeProvider
import com.wire.kalium.logic.data.call.CallStatus
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.call.usecase.AnswerCallUseCase
import com.wire.kalium.logic.feature.call.usecase.EndCallUseCase
import com.wire.kalium.logic.feature.call.usecase.GetIncomingCallsUseCase
import com.wire.kalium.logic.feature.call.usecase.GetNovaCallEndInfoUseCase
import com.wire.kalium.logic.feature.call.usecase.MuteCallUseCase
import com.wire.kalium.logic.feature.call.usecase.ObserveEstablishedCallsUseCase
import com.wire.kalium.logic.feature.call.usecase.ObserveNovaCallEndInfoUseCase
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
    private val getNovaCallEndInfo: GetNovaCallEndInfoUseCase,
    private val observeNovaCallEndInfo: ObserveNovaCallEndInfoUseCase,
    private val currentTimeProvider: CurrentTimeProvider = CurrentTimeProvider.Default,
) : ActionsViewModel<IncomingCallViewActions>() {
    @AssistedFactory
    interface Factory {
        fun create(conversationId: ConversationId): IncomingCallViewModel
    }

    private lateinit var observeIncomingCallJob: Job
    private var isAnswering = false
    /** The call was in the incoming list while this screen watched it, i.e. it rang here. */
    private var sawRinging = false
    private var withdrawWatch: Job? = null

    /** +1 whenever a ringing call appears here (after none, or as a new attempt); binds an Accept to its call. */
    private var ringingGeneration = 0
    private var ringingPresent = false
    /** The attempt id of the call ringing here, kept until its end has been evaluated. */
    private var observedAttemptId: String? = null
    /** The ringing call (generation) an Accept was asked for by a tap or auto-answer, until done or dropped. */
    private var pendingAccept: Int? = null
    /** The ringing call the "join anyway" dialog was shown for. */
    private var joinAnywayFor: Int? = null
    private val observeEstablishedCallSharedFlow = MutableSharedFlow<ConversationId?>(replay = 1)

    var incomingCallState by mutableStateOf(IncomingCallState())
        private set

    /** Nova foreground ringing: Kalium's attempt id of the call ringing on this screen right now; null if none. */
    var ringingAttemptId: String? by mutableStateOf(null)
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
                if (it != null) {
                    sawRinging = true
                    noteRinging()
                    if (incomingCallState.endScreen != null) {
                        // A new call rings in this conversation behind the shown end screen: it replaces the end
                        // screen (and its timer, which lives in that screen) and rings here again.
                        withdrawWatch?.cancel()
                        incomingCallState = incomingCallState.copy(flowState = IncomingCallState.FlowState.Default, endScreen = null)
                    }
                } else if (incomingCallState.flowState !is IncomingCallState.FlowState.CallClosed) {
                    // Left the list without Accept or Decline on this screen: missed, answered elsewhere,
                    // or handled from the notification. Only a missed 1:1 call gets the end screen.
                    // The ringing call is gone: an Accept still waiting (microphone prompt, unlock) is dropped.
                    ringingPresent = false
                    ringingAttemptId = null
                    pendingAccept = null
                    joinAnywayFor = null
                    val endScreen = novaCallEndForIncoming(
                        // Exactly the attempt that rang here, even if a newer one already replaced it.
                        info = getNovaCallEndInfo(conversationId, observedAttemptId),
                        sawRinging = sawRinging,
                        selfUserId = currentAccount,
                        now = currentTimeProvider(),
                    )
                    incomingCallState =
                        incomingCallState.copy(
                            flowState = IncomingCallState.FlowState.CallClosed,
                            endScreen = endScreen,
                            shouldShowJoinCallAnywayDialog = false,
                        )
                    endScreen?.let(::watchForHandledElsewhere)
                }
            }
        }
    }

    /**
     * A missed screen stays until a tap. If another own client answered or declined exactly this call and its signal
     * arrives only after the close, the screen is withdrawn (it closes without content).
     */
    private fun watchForHandledElsewhere(shown: NovaCallEndState) {
        withdrawWatch?.cancel()
        if (shown.kind != NovaCallEndKind.Missed) return
        withdrawWatch = viewModelScope.launch {
            observeNovaCallEndInfo(conversationId).first { novaCallEndWithdrawn(shown, it) }
            if (incomingCallState.endScreen == shown) {
                incomingCallState = incomingCallState.copy(endScreen = shown.copy(withdrawn = true))
            }
        }
    }

    private fun noteRinging() {
        val attemptId = getNovaCallEndInfo(conversationId, null)
            ?.takeIf { it.callStatus == CallStatus.INCOMING }
            ?.attemptId
        val newAttempt = attemptId != null && observedAttemptId != null && attemptId != observedAttemptId
        if (!ringingPresent || newAttempt) {
            ringingGeneration++
            pendingAccept = null
            joinAnywayFor = null
        }
        ringingPresent = true
        if (attemptId != null) observedAttemptId = attemptId
        ringingAttemptId = attemptId
    }

    /**
     * Accept was asked for (tap, notification or auto-answer). Binds it to the call ringing now; the microphone
     * prompt or an unlock may come in between. Returns false when nothing rings here.
     */
    fun beginAccept(): Boolean {
        if (!ringingPresent || incomingCallState.flowState !is IncomingCallState.FlowState.Default) return false
        pendingAccept = ringingGeneration
        return true
    }

    /** After the microphone prompt or unlock: accepts only if the same call still rings; otherwise drops it silently. */
    fun confirmAccept() {
        val generation = pendingAccept ?: return
        pendingAccept = null
        acceptRinging(generation)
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

    private fun showJoinCallAnywayDialog(generation: Int) {
        joinAnywayFor = generation
        incomingCallState = incomingCallState.copy(shouldShowJoinCallAnywayDialog = true)
    }

    fun dismissJoinCallAnywayDialog() {
        incomingCallState = incomingCallState.copy(shouldShowJoinCallAnywayDialog = false)
    }

    fun acceptCallAnyway() {
        val generation = joinAnywayFor ?: return
        joinAnywayFor = null
        viewModelScope.launch {
            if (!isRinging(generation)) return@launch
            observeEstablishedCallSharedFlow.firstOrNull()?.let {
                endCall(it)
                // we need to update mute state to false, so if the user re-join the call te mic will will be muted
                muteCall(it, false)
                delay(DELAY_END_CALL)
            }
            acceptRinging(generation)
        }
    }

    /** Accepts the call ringing now (bound at once to that call). */
    fun acceptCall() {
        if (beginAccept()) confirmAccept()
    }

    private fun isRinging(generation: Int): Boolean =
        ringingPresent && generation == ringingGeneration &&
            incomingCallState.flowState !is IncomingCallState.FlowState.CallClosed

    /** Accepts only the call of [generation]; a call that ended in between (or a newer one) is never accepted. */
    private fun acceptRinging(generation: Int) {
        viewModelScope.launch {
            if (isAnswering || !isRinging(generation)) return@launch
            val establishedCall = observeEstablishedCallSharedFlow.first()
            if (isAnswering || !isRinging(generation)) return@launch
            if (establishedCall != null) {
                showJoinCallAnywayDialog(generation)
            } else {
                isAnswering = true
                dismissJoinCallAnywayDialog()
                observeIncomingCallJob.cancel()

                // Foreground service with the microphone type must run before the media starts, otherwise
                // Android silences the microphone when the user leaves the app during the first seconds.
                servicesManager.startCallServiceForAnswering(currentAccount, conversationId)
                callNotificationManager.markIncomingCallAnswered(currentAccount, conversationId)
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
