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
import com.wire.kalium.logic.feature.call.usecase.AnswerCallUseCase
import com.wire.kalium.logic.feature.call.usecase.EndCallUseCase
import com.wire.kalium.logic.feature.call.usecase.GetIncomingCallsUseCase
import com.wire.kalium.logic.feature.call.usecase.MuteCallUseCase
import com.wire.kalium.logic.feature.call.usecase.ObserveEstablishedCallsUseCase
import com.wire.kalium.logic.feature.call.usecase.RejectCallUseCase
import com.wire.kalium.logic.feature.message.SendTextMessageUseCase
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import com.wire.android.appLogger
import com.wire.kalium.logic.data.call.RecentlyEndedCallMetadata
import com.wire.kalium.logic.data.conversation.Conversation
import com.wire.kalium.logic.feature.call.usecase.ObserveRecentlyEndedCallMetadataUseCase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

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
    private val sendTextMessage: SendTextMessageUseCase,
    private val observeRecentlyEndedCallMetadata: ObserveRecentlyEndedCallMetadataUseCase,
) : ActionsViewModel<IncomingCallViewActions>() {
    @AssistedFactory
    interface Factory {
        fun create(conversationId: ConversationId): IncomingCallViewModel
    }

    private lateinit var observeIncomingCallJob: Job
    private var isAnswering = false
    // Nova E2E: Ablehnen (auch mit Nachricht) läuft – kein Annehmen und keine Benachrichtigung mehr (Grok 01.12.)
    private var isDeclining = false
    // Zuletzt beendeter Anruf (Kalium, mit AVS-Grund) und wann er ankam – für „Verpasster Anruf“
    private val lastEndedCall = MutableStateFlow<Pair<Long, RecentlyEndedCallMetadata>?>(null)
    private val observeEstablishedCallSharedFlow = MutableSharedFlow<ConversationId?>(replay = 1)
    // Nova E2E: Kalium hat den Anruf (mit AVS-Videokennzeichen) in dieser Sitzung schon gemeldet.
    private val callSeen = MutableStateFlow(false)
    private val createdAt = System.currentTimeMillis()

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
            launch {
                observeRecentlyEndedCallMetadata().collect { lastEndedCall.value = System.currentTimeMillis() to it }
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

    /**
     * Nova E2E (Grok 02.12.): Nach einem Prozess-Neustart stellt Android den Klingel-Bildschirm wieder her, Kaliums
     * Anrufspeicher ist aber leer, bis AVS den Anruf erneut meldet – erst dann mit dem richtigen Videokennzeichen.
     * Eine leere Liste heißt deshalb erst „beendet“, wenn der Anruf schon einmal da war oder nach
     * [CALL_REAPPEAR_TIMEOUT_MS] nicht wiederkommt.
     */
    private suspend fun observeIncomingCall() = coroutineScope {
        val calls = incomingCalls().distinctUntilChanged()
        // Knöpfe erst sichtbar sperren, wenn das Warten wirklich auffällt – im Normalfall ist der Anruf sofort da.
        val dimJob = launch {
            delay(CALL_WAIT_VISIBLE_AFTER_MS)
            if (!callSeen.value) incomingCallState = incomingCallState.copy(waitingForCall = true)
        }
        // Erster von: Anruf (wieder) da · Anruf in der Wartezeit beendet (für „Verpasst“) · Frist abgelaufen.
        val appeared = withTimeoutOrNull(CALL_REAPPEAR_TIMEOUT_MS) {
            merge(
                calls.filter { list -> list.any { it.conversationId == conversationId } }.map { true },
                lastEndedCall.filter { it != null && it.first >= createdAt }.map { false },
            ).first()
        }
        dimJob.cancel()
        if (appeared != true) {
            closeAsEndedElsewhere()
            return@coroutineScope
        }
        callSeen.value = true
        incomingCallState = incomingCallState.copy(waitingForCall = false)
        calls.collect { list ->
            if (list.none { it.conversationId == conversationId }) closeAsEndedElsewhere()
        }
    }

    // Weder angenommen noch abgelehnt (beides beendet die Beobachtung): der Anruf endete woanders.
    private suspend fun closeAsEndedElsewhere() {
        incomingCallState = incomingCallState.copy(flowState = IncomingCallState.FlowState.CallClosed)
        val missed = wasMissed(goneAt = System.currentTimeMillis())
        incomingCallState = incomingCallState.copy(missedCheckDone = true, missedCall = missed)
    }

    /**
     * Nova E2E Variante D: „Verpasster Anruf“ nur, wenn Kalium den Anruf als eingehend, 1:1, nie verbunden und vom
     * Anrufer abgebrochen bzw. abgelaufen meldet – nicht bei „auf anderem Gerät angenommen“ (AVS 5) oder abgelehnt (10).
     * Der beendete Anruf aus observeLastActiveCall… ist dafür ungeeignet: Kalium filtert geschlossene Anrufe dort heraus.
     */
    private suspend fun wasMissed(goneAt: Long): Boolean {
        val ended = withTimeoutOrNull(MISSED_DECISION_TIMEOUT_MS) {
            lastEndedCall.first { it != null && it.first >= goneAt - MISSED_MATCH_WINDOW_MS }
        }?.second ?: return false
        return !ended.callDetails.isOutgoingCall &&
            ended.callDetails.callDurationInSeconds == 0L &&
            ended.conversationDetails.conversationType == Conversation.Type.OneOnOne &&
            ended.callEndReason in MISSED_AVS_REASONS
    }

    fun declineCall() {
        // Vor dem bekannten Anruf (Neustart) würde Ablehnen ins Leere gehen – Knöpfe sind dann gesperrt.
        if (!callSeen.value) return
        isDeclining = true
        incomingCallState = incomingCallState.copy(missedCheckDone = true, missedCall = false)
        viewModelScope.launch {
            observeIncomingCallJob.cancel()
            callNotificationManager.hideIncomingCallNotification(currentAccount.toString(), conversationId.toString())
            incomingCallState = incomingCallState.copy(flowState = IncomingCallState.FlowState.CallClosed)
            launch { rejectCall(conversationId = conversationId) }
            sendAction(IncomingCallViewActions.RejectedCall(conversationId))
        }
    }

    /**
     * Nova E2E Variante D (Joe, 01.12.): ablehnen, Schnellantwort senden, danach den Chat öffnen.
     * Der Bildschirm bleibt bis zum Senden (höchstens [QUICK_REPLY_TIMEOUT_MS]) stehen; die Nachricht
     * liegt danach in jedem Fall in der Warteschlange der Unterhaltung.
     */
    fun declineWithMessage(text: String) {
        if (!callSeen.value) return
        if (text.isBlank()) return declineCall()
        if (isDeclining || isAnswering) return
        isDeclining = true
        incomingCallState = incomingCallState.copy(missedCheckDone = true, missedCall = false)
        viewModelScope.launch {
            observeIncomingCallJob.cancel()
            callNotificationManager.hideIncomingCallNotification(currentAccount.toString(), conversationId.toString())
            try {
                rejectCall(conversationId = conversationId)
                withTimeoutOrNull(QUICK_REPLY_TIMEOUT_MS) { sendTextMessage(conversationId, text) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                appLogger.w("IncomingCallViewModel: quick reply failed: ${e::class.simpleName}")
            } finally {
                sendAction(IncomingCallViewActions.RejectedWithMessage(conversationId))
            }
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
            if (isAnswering || isDeclining || incomingCallState.flowState is IncomingCallState.FlowState.CallClosed) return@launch
            // Erst annehmen, wenn AVS den Anruf (wieder) kennt – sonst ginge das Annehmen ins Leere.
            if (!callSeen.value) return@launch
            val establishedCall = observeEstablishedCallSharedFlow.first()
            if (isAnswering || isDeclining || incomingCallState.flowState is IncomingCallState.FlowState.CallClosed) return@launch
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
                acceptCall(conversationId = conversationId)
                incomingCallState = incomingCallState.copy(
                    flowState = IncomingCallState.FlowState.CallAccepted(conversationId)
                )
            }
        }
    }

    fun bringBackNotificationIfNeeded() {
        viewModelScope.launch {
            if (isAnswering || isDeclining || incomingCallState.flowState !is IncomingCallState.FlowState.Default) return@launch
            if (!callSeen.value) return@launch
            callNotificationManager.bringBackIncomingCallNotification(currentAccount.toString(), conversationId.toString())
        }
    }

    companion object {
        const val DELAY_END_CALL = 200L
        const val QUICK_REPLY_TIMEOUT_MS = 3_000L
        const val MISSED_DECISION_TIMEOUT_MS = 1_500L
        const val MISSED_MATCH_WINDOW_MS = 3_000L
        const val CALL_REAPPEAR_TIMEOUT_MS = 8_000L
        const val CALL_WAIT_VISIBLE_AFTER_MS = 500L
        // AVS CallClosedReason: NORMAL 0, TIMEOUT 2, CANCELLED 4, TIMEOUT_ECONN 8
        val MISSED_AVS_REASONS = setOf(0, 2, 4, 8)
    }
}

sealed interface IncomingCallViewActions {
    data class RejectedCall(val conversationId: ConversationId) : IncomingCallViewActions
    data class RejectedWithMessage(val conversationId: ConversationId) : IncomingCallViewActions
}
