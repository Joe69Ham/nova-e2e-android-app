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
import com.wire.kalium.logic.data.call.VideoState
import com.wire.kalium.logic.feature.call.usecase.RejectCallUseCase
import com.wire.kalium.logic.feature.call.usecase.video.UpdateVideoStateUseCase
import com.wire.kalium.logic.feature.message.MessageOperationResult
import com.wire.kalium.logic.feature.message.SendTextMessageUseCase
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import com.wire.android.appLogger
import com.wire.kalium.logic.data.call.RecentlyEndedCallMetadata
import com.wire.kalium.logic.feature.call.usecase.ObserveRecentlyEndedCallMetadataUseCase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@Suppress("LongParameterList", "TooManyFunctions")
@WireAssistedViewModelBinding(CallingManualViewModelFactoryGroup::class)
class IncomingCallViewModel @AssistedInject constructor(
    @Assisted val conversationId: ConversationId,
    @CurrentAccount val currentAccount: UserId,
    private var callNotificationManager: CallNotificationManager,
    private val incomingCalls: GetIncomingCallsUseCase,
    private val rejectCall: RejectCallUseCase,
    private val acceptCall: AnswerCallUseCase,
    private val updateVideoState: UpdateVideoStateUseCase,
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
    // Eine Aktion pro Anruf. Gesetzt, sobald Annehmen oder Ablehnen startet, nicht erst nach Kalium.
    private var actionClaimed = false
    // Zustandsautomat: Berechtigung erst nach der Reservierung. Ein verworfener Versuch schreibt nichts mehr.
    private var acceptAttempt: AcceptAttempt? = null
    private var nextAttemptId = 0L
    private var authorizedVideo: Boolean? = null
    // Zuletzt beendeter Anruf (Kalium, mit AVS-Grund) und wann er ankam – für „Verpasster Anruf“
    private val lastEndedCall = MutableStateFlow<Pair<Long, RecentlyEndedCallMetadata>?>(null)
    // Anruf-Instanz, solange der eingehende Anruf noch da ist. Ein fremdes Endereignis trägt eine andere.
    private var ringingCallId: String? = null
    private var missedWait: Job? = null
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
            launch {
                observeRecentlyEndedCallMetadata().collect { ended ->
                    lastEndedCall.value = System.currentTimeMillis() to ended
                    publishMissedIfReady()
                }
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
            val call = calls.find { it.conversationId == conversationId }
            if (call != null) {
                call.callId?.let { ringingCallId = it }
            } else if (incomingCallState.flowState is IncomingCallState.FlowState.Default) {
                // Weder angenommen noch abgelehnt (beides beendet diese Beobachtung): der Anruf endete woanders.
                incomingCallState = incomingCallState.copy(
                    flowState = IncomingCallState.FlowState.CallClosed,
                    actionsLocked = true,
                )
                publishMissedIfReady()
                scheduleMissedFallback()
            }
        }
    }

    /**
     * „Verpasster Anruf“ nur für dieses Gespräch. Das Endereignis trägt die Konversations-ID und, falls vorhanden,
     * die Anruf-ID. Gründe 0, 2, 4 und 8, Dauer 0, nicht ausgehend. Grund 5 (woanders angenommen), 7 (läuft noch)
     * und 10 (abgelehnt) sind kein verpasster Anruf, auch in der Gruppe. Ein lokales Ablehnen bleibt falsch.
     * Fehlt das Ereignis noch, wird nicht voreilig entschieden.
     */
    private fun publishMissedIfReady() {
        if (isDeclining || incomingCallState.missedCheckDone) return
        if (incomingCallState.flowState !is IncomingCallState.FlowState.CallClosed) return
        val decision = missedDecision(lastEndedCall.value?.second) ?: return
        missedWait?.cancel()
        incomingCallState = incomingCallState.copy(missedCheckDone = true, missedCall = decision)
    }

    private fun scheduleMissedFallback() {
        if (incomingCallState.missedCheckDone || isDeclining) return
        missedWait?.cancel()
        missedWait = viewModelScope.launch {
            delay(END_EVENT_WAIT_MS)
            if (!incomingCallState.missedCheckDone && !isDeclining &&
                incomingCallState.flowState is IncomingCallState.FlowState.CallClosed
            ) {
                appLogger.i("IncomingCallViewModel: no attributable end event, closing without missed")
                incomingCallState = incomingCallState.copy(missedCheckDone = true, missedCall = false)
            }
        }
    }

    /**
     * Null heißt: dieses Ereignis ist ein anderes Gespräch oder eine andere Anruf-Instanz. Weiter warten.
     * Ohne Konversations-ID lässt sich nichts zuordnen: kein verpasster Anruf.
     */
    private fun missedDecision(ended: RecentlyEndedCallMetadata?): Boolean? {
        if (ended == null) return null
        val endedConversation = ended.conversationId ?: return false
        if (endedConversation != conversationId) return null
        val eventCallId = ended.callId
        val ours = ringingCallId
        if (eventCallId != null && ours != null && eventCallId != ours) return null
        if (ended.callDetails.isOutgoingCall || ended.callDetails.callDurationInSeconds != 0L) return false
        return ended.callEndReason in MISSED_REASONS
    }

    /**
     * Reserviert Annehmen für genau diesen Anruf, bevor eine Berechtigung gefragt wird.
     * Eine neue Reservierung verwirft die vorherige. Deren späteres Ergebnis wird ignoriert.
     * Null: Annehmen oder Ablehnen läuft schon, oder der Anruf ist nicht mehr offen.
     */
    fun reserveAccept(withVideo: Boolean): Long? {
        if (actionClaimed || isAnswering || isDeclining) return null
        if (incomingCallState.flowState !is IncomingCallState.FlowState.Default) return null
        if (incomingCallState.shouldShowJoinCallAnywayDialog) return null
        val id = ++nextAttemptId
        acceptAttempt = AcceptAttempt(id = id, withVideo = withVideo)
        return id
    }

    fun isAcceptAttemptCurrent(attemptId: Long): Boolean = acceptAttempt?.id == attemptId

    /** Mikrofon verweigert oder Kamera endgültig abgelehnt: dieser Versuch darf nichts mehr schreiben. */
    fun abandonAccept(attemptId: Long) {
        if (acceptAttempt?.id == attemptId) acceptAttempt = null
    }

    /**
     * Berechtigung eines reservierten Versuchs. Ein verworfener Versuch kehrt sofort zurück,
     * ohne Kamera zu schreiben und ohne anzunehmen. Die Videowahl wird erst hier, zusammen mit dem Annehmen, festgehalten.
     */
    fun onAcceptPermission(attemptId: Long, microphoneGranted: Boolean, cameraGranted: Boolean) {
        val attempt = acceptAttempt ?: return
        if (attempt.id != attemptId) return
        acceptAttempt = null
        if (!microphoneGranted) return
        if (!tryClaimAction()) return
        authorizedVideo = attempt.withVideo && cameraGranted
        viewModelScope.launch {
            val establishedCall = observeEstablishedCallSharedFlow.first()
            if (isDeclining || incomingCallState.flowState is IncomingCallState.FlowState.CallClosed) {
                authorizedVideo = null
                releaseClaim()
                return@launch
            }
            if (establishedCall != null) {
                showJoinCallAnywayDialog()
            } else {
                writeAuthorizedVideo()
                answerIncoming()
            }
        }
    }

    fun declineCall() {
        acceptAttempt = null
        authorizedVideo = null
        if (!tryClaimAction()) return
        missedWait?.cancel()
        isDeclining = true
        incomingCallState = incomingCallState.copy(missedCheckDone = true, missedCall = false, actionsLocked = true)
        viewModelScope.launch {
            observeIncomingCallJob.cancel()
            callNotificationManager.hideIncomingCallNotification(currentAccount.toString(), conversationId.toString())
            incomingCallState = incomingCallState.copy(flowState = IncomingCallState.FlowState.CallClosed)
            launch { rejectCall(conversationId = conversationId) }
            sendAction(IncomingCallViewActions.RejectedCall(conversationId))
        }
    }

    /**
     * Erste Aktion gewinnt. Ein zweites Annehmen oder Ablehnen, auch während Kalium noch läuft, läuft nicht mit.
     */
    private fun tryClaimAction(): Boolean {
        if (actionClaimed || isAnswering || isDeclining) return false
        if (incomingCallState.flowState !is IncomingCallState.FlowState.Default) return false
        actionClaimed = true
        incomingCallState = incomingCallState.copy(actionsLocked = true)
        return true
    }

    private fun releaseClaim() {
        if (isAnswering || isDeclining) return
        actionClaimed = false
        incomingCallState = incomingCallState.copy(actionsLocked = false)
    }

    /**
     * Nova E2E Variante D (Joe, 01.12.): ablehnen, Schnellantwort senden, danach den Chat öffnen.
     * Der Bildschirm ruft das erst nach erfolgreichem Entsperren auf. Ist der Anruf dann nicht mehr eingehend,
     * wird weder abgelehnt noch geschrieben, und die Klingelknöpfe bleiben bedienbar.
     * Ablehnen, Senden und Chat-Start sind getrennte Ergebnisse. Nur ein bestätigtes Senden öffnet den Chat.
     */
    fun declineWithMessage(text: String) {
        if (text.isBlank()) return declineCall()
        acceptAttempt = null
        authorizedVideo = null
        if (!tryClaimAction()) return
        viewModelScope.launch {
            val stillIncoming = incomingCalls().first().any { it.conversationId == conversationId }
            if (!stillIncoming) {
                if (incomingCallState.flowState is IncomingCallState.FlowState.Default) {
                    releaseClaim()
                }
                return@launch
            }
            missedWait?.cancel()
            isDeclining = true
            incomingCallState = incomingCallState.copy(actionsLocked = true)
            val rejected = try {
                rejectCall(conversationId = conversationId)
                true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                appLogger.w("IncomingCallViewModel: quick reply decline failed: ${e::class.simpleName}")
                false
            }
            if (!rejected) {
                isDeclining = false
                releaseClaim()
                incomingCallState = incomingCallState.copy(quickReplyFailed = true)
                sendAction(IncomingCallViewActions.QuickReplyFailed(conversationId))
                if (incomingCallState.flowState is IncomingCallState.FlowState.CallClosed) {
                    scheduleMissedFallback()
                }
                return@launch
            }
            observeIncomingCallJob.cancel()
            callNotificationManager.hideIncomingCallNotification(currentAccount.toString(), conversationId.toString())
            // Klingelansicht verlassen, sobald abgelehnt ist. Der Versand darf die Knöpfe nicht tot stehen lassen.
            incomingCallState = incomingCallState.copy(
                flowState = IncomingCallState.FlowState.CallClosed,
                missedCheckDone = true,
                missedCall = false,
                actionsLocked = true,
                closedByQuickReply = true,
                quickReplyFailed = false,
            )
            val sent = try {
                val result = withTimeoutOrNull(QUICK_REPLY_TIMEOUT_MS) { sendTextMessage(conversationId, text) }
                result is MessageOperationResult.Success
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                appLogger.w("IncomingCallViewModel: quick reply send failed: ${e::class.simpleName}")
                false
            }
            if (sent) {
                sendAction(IncomingCallViewActions.RejectedWithMessage(conversationId))
            } else {
                incomingCallState = incomingCallState.copy(quickReplyFailed = true)
                sendAction(IncomingCallViewActions.QuickReplyFailed(conversationId))
            }
        }
    }

    fun dismissQuickReplyFailure() {
        if (incomingCallState.flowState !is IncomingCallState.FlowState.Default) return
        incomingCallState = incomingCallState.copy(quickReplyFailed = false)
    }

    private fun showJoinCallAnywayDialog() {
        incomingCallState = incomingCallState.copy(shouldShowJoinCallAnywayDialog = true)
    }

    fun dismissJoinCallAnywayDialog() {
        authorizedVideo = null
        incomingCallState = incomingCallState.copy(shouldShowJoinCallAnywayDialog = false)
        releaseClaim()
    }

    fun acceptCallAnyway() {
        viewModelScope.launch {
            if (isDeclining || isAnswering) return@launch
            if (incomingCallState.flowState is IncomingCallState.FlowState.CallClosed) {
                dismissJoinCallAnywayDialog()
                return@launch
            }
            // Der neue Anruf kann weg sein, während der Dialog noch offen ist. Den laufenden Anruf dann nicht beenden.
            val stillIncoming = incomingCalls().first().any { it.conversationId == conversationId }
            if (!stillIncoming || incomingCallState.flowState is IncomingCallState.FlowState.CallClosed) {
                dismissJoinCallAnywayDialog()
                return@launch
            }
            val establishedCall = observeEstablishedCallSharedFlow.firstOrNull()
            if (isDeclining || incomingCallState.flowState is IncomingCallState.FlowState.CallClosed) return@launch
            establishedCall?.let {
                endCall(it)
                // we need to update mute state to false, so if the user re-join the call te mic will will be muted
                muteCall(it, false)
                delay(DELAY_END_CALL)
            }
            if (isDeclining || incomingCallState.flowState is IncomingCallState.FlowState.CallClosed) return@launch
            val stillThere = incomingCalls().first().any { it.conversationId == conversationId }
            if (!stillThere) {
                dismissJoinCallAnywayDialog()
                return@launch
            }
            writeAuthorizedVideo()
            answerIncoming()
        }
    }

    private suspend fun writeAuthorizedVideo() {
        val video = authorizedVideo ?: return
        updateVideoState(conversationId, if (video) VideoState.STARTED else VideoState.STOPPED)
    }

    fun acceptCall() {
        if (!tryClaimAction()) return
        viewModelScope.launch {
            val establishedCall = observeEstablishedCallSharedFlow.first()
            if (isDeclining || incomingCallState.flowState is IncomingCallState.FlowState.CallClosed) {
                releaseClaim()
                return@launch
            }
            if (establishedCall != null) {
                showJoinCallAnywayDialog()
            } else {
                answerIncoming()
            }
        }
    }

    private suspend fun answerIncoming() {
        isAnswering = true
        incomingCallState = incomingCallState.copy(
            shouldShowJoinCallAnywayDialog = false,
            actionsLocked = true,
        )
        observeIncomingCallJob.cancel()

        // Foreground service with the microphone type must run before the media starts, otherwise
        // Android silences the microphone when the user leaves the app during the first seconds.
        servicesManager.startCallServiceForAnswering(currentAccount, conversationId)
        callNotificationManager.markIncomingCallAnswered(currentAccount, conversationId)
        acceptCall(conversationId = conversationId)
        incomingCallState = incomingCallState.copy(
            flowState = IncomingCallState.FlowState.CallAccepted(conversationId),
            actionsLocked = true,
        )
    }

    fun bringBackNotificationIfNeeded() {
        viewModelScope.launch {
            if (isAnswering || isDeclining || actionClaimed ||
                incomingCallState.flowState !is IncomingCallState.FlowState.Default
            ) return@launch
            callNotificationManager.bringBackIncomingCallNotification(currentAccount.toString(), conversationId.toString())
        }
    }

    private data class AcceptAttempt(val id: Long, val withVideo: Boolean)

    companion object {
        const val DELAY_END_CALL = 200L
        const val QUICK_REPLY_TIMEOUT_MS = 3_000L
        const val END_EVENT_WAIT_MS = 2_000L

        /** NORMAL, TIMEOUT, CANCELLED, TIMEOUT_ECONN. Nicht 5, 7 oder 10. Gilt auch für Gruppen. */
        private val MISSED_REASONS = setOf(0, 2, 4, 8)
    }
}

sealed interface IncomingCallViewActions {
    data class RejectedCall(val conversationId: ConversationId) : IncomingCallViewActions
    data class RejectedWithMessage(val conversationId: ConversationId) : IncomingCallViewActions
    data class QuickReplyFailed(val conversationId: ConversationId) : IncomingCallViewActions
}
