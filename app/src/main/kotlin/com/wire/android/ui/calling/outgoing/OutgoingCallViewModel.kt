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

package com.wire.android.ui.calling.outgoing

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wire.android.R
import com.wire.android.appLogger
import com.wire.android.media.CallRinger
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.feature.call.usecase.EndCallUseCase
import com.wire.kalium.logic.feature.call.usecase.IsLastCallClosedUseCase
import com.wire.kalium.logic.feature.call.usecase.ObserveEstablishedCallsUseCase
import com.wire.kalium.logic.feature.call.usecase.ObserveOutgoingCallUseCase
import com.wire.kalium.logic.feature.call.usecase.StartCallUseCase
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.annotations.VisibleForTesting
import java.util.Calendar
import com.wire.android.di.metro.WireAssistedViewModelBinding
import com.wire.android.ui.calling.CallingManualViewModelFactoryGroup

@Suppress("LongParameterList")
@WireAssistedViewModelBinding(CallingManualViewModelFactoryGroup::class)
class OutgoingCallViewModel @AssistedInject constructor(
    @Assisted val conversationId: ConversationId,
    private val observeEstablishedCalls: ObserveEstablishedCallsUseCase,
    private val observeOutgoingCall: ObserveOutgoingCallUseCase,
    private val startCall: StartCallUseCase,
    private val endCall: EndCallUseCase,
    private val isLastCallClosed: IsLastCallClosedUseCase,
    private val callRinger: CallRinger
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(conversationId: ConversationId): OutgoingCallViewModel
    }

    /** Start dieser Ansicht. Ein wiederhergestellter, früherer Wert darf einen laufenden Anruf nicht verwerfen. */
    private val attemptStart = MutableStateFlow(Calendar.getInstance().timeInMillis)
    private val callGate = Mutex()
    private var hangUpRequested: Boolean = false
    private var startRequested: Boolean = false
    private var wasCallHangUp: Boolean = false
    private var handedToEstablished = false
    private var cameraHandedOff = false

    var state by mutableStateOf(OutgoingCallState())
        private set

    init {
        viewModelScope.launch {
            launch { initiateCall() }
            launch { observeStartedCall() }
            launch { observeClosedCall() }
        }
    }

    /**
     * Die Activity merkt sich den Start über Neuerstellung hinweg.
     * Nur ein früherer Wert ersetzt den lokalen, damit ein neuer ViewModel-Stand den Anruf nicht verwirft.
     */
    fun bindAttempt(startMillis: Long) {
        attemptStart.update { current -> if (startMillis < current) startMillis else current }
    }

    private suspend fun observeStartedCall() {
        combine(observeEstablishedCalls(), attemptStart) { calls, start -> calls to start }
            .collect { (calls, start) ->
                // Die Sperre nur für die Entscheidung, nicht über das Warten auf das nächste Ereignis.
                callGate.withLock {
                    if (handedToEstablished || hangUpRequested || wasCallHangUp) return@withLock
                    val ours = calls.find { it.conversationId == conversationId } ?: return@withLock
                    // Ein noch nicht beendeter vorheriger Anruf derselben Unterhaltung ist kein neuer Verbindungsaufbau.
                    val startedAt = ours.establishedTime?.toEpochMilliseconds()
                    if (startedAt != null && startedAt < start) return@withLock
                    handedToEstablished = true
                    onCallEstablished()
                }
            }
    }

    private suspend fun observeClosedCall() {
        attemptStart.collectLatest { start ->
            isLastCallClosed(
                conversationId = conversationId,
                startedTime = start
            ).collect { isCurrentCallClosed ->
                if (!isCurrentCallClosed) return@collect
                callGate.withLock {
                    if (wasCallHangUp) return@withLock
                    stopRingerAndMarkCallAsHungUp()
                    state = state.copy(flowState = OutgoingCallState.FlowState.CallClosed)
                }
            }
        }
    }

    private fun stopRingerAndMarkCallAsHungUp() {
        hangUpRequested = true
        wasCallHangUp = true
        callRinger.stop()
    }

    private fun onCallEstablished() {
        callRinger.ring(R.raw.ready_to_talk, isLooping = false, isIncomingCall = false)
        state = state.copy(flowState = OutgoingCallState.FlowState.CallEstablished)
    }

    @VisibleForTesting
    suspend fun initiateCall() {
        // Nicht unter der Sperre auf den ersten Stand warten, sonst kann Auflegen nicht mehr hinein.
        val outgoing = observeOutgoingCall().first()
        callGate.withLock {
            if (startRequested || hangUpRequested || wasCallHangUp) return@withLock
            startRequested = true
            if (outgoing.isNotEmpty()) return@withLock
            publishStartResult(startCall(conversationId = conversationId))
        }
    }

    private suspend fun publishStartResult(result: StartCallUseCase.Result) {
        if (hangUpRequested || wasCallHangUp) {
            finishHangUp()
            return
        }
        when (result) {
            StartCallUseCase.Result.Success -> callRinger.ring(
                resource = R.raw.ringing_from_me,
                isIncomingCall = false
            )

            StartCallUseCase.Result.SyncFailure,
            StartCallUseCase.Result.StartFailure -> {
                // TODO: handle case where start call fails
                appLogger.i("Failed to start call")
            }
        }
    }

    /** Nur aufrufen, während [callGate] gehalten wird. */
    private suspend fun finishHangUp() {
        if (wasCallHangUp) return
        stopRingerAndMarkCallAsHungUp()
        endCall(conversationId)
        state = state.copy(flowState = OutgoingCallState.FlowState.CallClosed)
    }

    fun onCameraRequested(on: Boolean) {
        if (cameraHandedOff) return
        state = state.copy(cameraRequested = on)
    }

    /**
     * Kamera-Wahl, ohne sie zu verbrauchen. Null heißt: der Schreibvorgang ist schon bestätigt.
     * Eine neue Activity kann dieselbe Wahl noch einmal schreiben, solange das nicht der Fall ist.
     */
    fun pendingCameraChoice(): Boolean? {
        if (cameraHandedOff) return null
        return state.cameraRequested
    }

    /** Erst nach erfolgreichem Schreiben. True, wenn diese Activity die Navigation auslösen soll. */
    fun completeCameraHandoff(): Boolean {
        if (cameraHandedOff) return false
        cameraHandedOff = true
        return true
    }

    fun hangUpCall() {
        // Vor der Sperre, damit ein noch laufender Start das Auflegen nicht übersieht.
        if (hangUpRequested || wasCallHangUp) return
        hangUpRequested = true
        viewModelScope.launch {
            callGate.withLock { finishHangUp() }
        }
    }
}
