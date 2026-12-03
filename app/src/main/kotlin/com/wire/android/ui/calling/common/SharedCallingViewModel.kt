/*
 * Wire
 * Copyright (C) 2025 Wire Swiss GmbH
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

package com.wire.android.ui.calling.common

import android.view.View
import androidx.camera.core.impl.ImageOutputConfig.RotationValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.wire.android.appLogger
import com.wire.android.mapper.UserTypeMapper
import com.wire.android.model.ImageAsset
import com.wire.android.ui.calling.model.CallState
import com.wire.android.ui.calling.model.getConversationName
import com.wire.android.ui.calling.usecase.HangUpCallUseCase
import com.wire.android.ui.common.ActionsViewModel
import com.wire.android.util.dispatchers.DispatcherProvider
import com.wire.kalium.logic.data.call.Call
import com.wire.kalium.logic.data.call.CallStatus
import com.wire.kalium.logic.data.call.ConversationTypeForCall
import com.wire.kalium.logic.data.call.RecentlyEndedCallMetadata
import com.wire.kalium.logic.data.call.VideoState
import com.wire.kalium.logic.data.conversation.Conversation
import com.wire.kalium.logic.data.conversation.ConversationDetails
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.feature.call.usecase.FlipToBackCameraUseCase
import com.wire.kalium.logic.feature.call.usecase.FlipToFrontCameraUseCase
import com.wire.kalium.logic.feature.call.usecase.MuteCallUseCase
import com.wire.kalium.logic.feature.call.usecase.ObserveLastActiveCallWithSortedParticipantsUseCase
import com.wire.kalium.logic.feature.call.usecase.ObserveRecentlyEndedCallMetadataUseCase
import com.wire.kalium.logic.feature.call.usecase.ObserveSpeakerUseCase
import com.wire.kalium.logic.feature.call.usecase.SetUIRotationUseCase
import com.wire.kalium.logic.feature.call.usecase.SetVideoPreviewUseCase
import com.wire.kalium.logic.feature.call.usecase.TurnLoudSpeakerOffUseCase
import com.wire.kalium.logic.feature.call.usecase.TurnLoudSpeakerOnUseCase
import com.wire.kalium.logic.feature.call.usecase.UnMuteCallUseCase
import com.wire.kalium.logic.feature.call.usecase.video.UpdateVideoStateUseCase
import com.wire.kalium.logic.feature.conversation.ObserveConversationDetailsUseCase
import com.wire.kalium.logic.util.PlatformRotation
import com.wire.kalium.logic.util.PlatformView
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import com.wire.android.di.metro.WireAssistedViewModelBinding
import com.wire.android.ui.calling.CallingManualViewModelFactoryGroup

@Suppress("LongParameterList", "TooManyFunctions")
@WireAssistedViewModelBinding(CallingManualViewModelFactoryGroup::class)
class SharedCallingViewModel @AssistedInject constructor(
    @Assisted val conversationId: ConversationId,
    private val conversationDetails: ObserveConversationDetailsUseCase,
    private val observeLastActiveCallWithSortedParticipants: ObserveLastActiveCallWithSortedParticipantsUseCase,
    private val hangUpCall: HangUpCallUseCase,
    private val muteCall: MuteCallUseCase,
    private val unMuteCall: UnMuteCallUseCase,
    private val updateVideoState: UpdateVideoStateUseCase,
    private val setVideoPreview: SetVideoPreviewUseCase,
    private val setUIRotationUseCase: SetUIRotationUseCase,
    private val turnLoudSpeakerOff: TurnLoudSpeakerOffUseCase,
    private val turnLoudSpeakerOn: TurnLoudSpeakerOnUseCase,
    private val flipToFrontCamera: FlipToFrontCameraUseCase,
    private val flipToBackCamera: FlipToBackCameraUseCase,
    private val observeSpeaker: ObserveSpeakerUseCase,
    private val observeRecentlyEndedCallMetadata: ObserveRecentlyEndedCallMetadataUseCase,
    private val userTypeMapper: UserTypeMapper,
    private val dispatchers: DispatcherProvider
) : ActionsViewModel<SharedCallingViewActions>() {
    @AssistedFactory
    interface Factory {
        fun create(conversationId: ConversationId): SharedCallingViewModel
    }

    var callState by mutableStateOf(CallState(conversationId))

    /** Live, bis Auflegen bestätigt ist. Rückruf bleibt zu, solange das nicht [CallTermination.Ended] ist. */
    var callTermination by mutableStateOf(CallTermination.Live)
        private set

    val callBackAllowed: Boolean
        get() = callTermination == CallTermination.Ended

    /** Kaliums Abschluss. Ohne Anruf-ID nicht für die Anzeige verwenden. */
    private val lastEndedCall = MutableStateFlow<Pair<Long, RecentlyEndedCallMetadata>?>(null)

    private var sawLiveCall = false
    private var endedAtMillis: Long? = null
    private var endedTalkCaptured = false
    private var endedTalkDetail: String? = null

    /** Zeitpunkt des Abschlusses. Tests setzen eine Uhr, die Oberfläche nicht. */
    internal var callClock: () -> Long = { System.currentTimeMillis() }

    /**
     * Kamera-Wunsch (Nur Audio / Mit Video / Umschalten). Gilt, bis ein Snapshot denselben Wert hat.
     * Ein älterer Call-Stand darf die Kamera nicht wieder einschalten (Grok 01.12.).
     */
    private var pinnedCameraOn: Boolean? = null

    /** Mit Video: VideoState.STARTED erst schreiben, wenn das Mikrofon erlaubt ist. */
    private var cameraWritePending: Boolean = false

    init {
        viewModelScope.launch {
            val callSharedFlow = observeLastActiveCallWithSortedParticipants(conversationId)
                .flowOn(dispatchers.default()).shareIn(this, started = SharingStarted.Lazily)

            launch {
                observeConversationDetails(this)
            }
            launch {
                observeCallState(callSharedFlow)
            }
            launch {
                observeOnSpeaker(this)
            }
            launch {
                observeRecentlyEndedCallMetadata().collect { ended ->
                    lastEndedCall.value = System.currentTimeMillis() to ended
                }
            }
        }
    }

    private suspend fun observeConversationDetails(coroutineScope: CoroutineScope) {
        conversationDetails(conversationId = conversationId)
            .filterIsInstance<ObserveConversationDetailsUseCase.Result.Success>() // TODO handle StorageFailure
            .map { it.conversationDetails }
            .flowOn(dispatchers.default())
            .shareIn(coroutineScope, SharingStarted.WhileSubscribed(1))
            .collect { details ->
                callState = when (details) {
                    is ConversationDetails.Group -> {
                        callState.copy(
                            conversationName = getConversationName(details.conversation.name),
                            conversationTypeForCall = ConversationTypeForCall.Conference,
                            protocolInfo = details.conversation.protocol,
                            mlsVerificationStatus = details.conversation.mlsVerificationStatus,
                            proteusVerificationStatus = details.conversation.proteusVerificationStatus
                        )
                    }

                    is ConversationDetails.OneOne -> {
                        callState.copy(
                            conversationName = getConversationName(details.otherUser.name),
                            avatarAssetId = details.otherUser.completePicture?.let { assetId ->
                                ImageAsset.UserAvatarAsset(assetId)
                            },
                            conversationTypeForCall = ConversationTypeForCall.OneOnOne,
                            membership = userTypeMapper.toMembership(details.otherUser.userType),
                            protocolInfo = details.conversation.protocol,
                            mlsVerificationStatus = details.conversation.mlsVerificationStatus,
                            proteusVerificationStatus = details.conversation.proteusVerificationStatus,
                            accentId = details.otherUser.accentId
                        )
                    }

                    else -> throw IllegalStateException("Invalid conversation type")
                }
            }
    }

    private suspend fun observeOnSpeaker(coroutineScope: CoroutineScope) {
        observeSpeaker()
            .flowOn(dispatchers.default())
            .shareIn(coroutineScope, SharingStarted.WhileSubscribed(1))
            .collectLatest {
                callState = callState.copy(isSpeakerOn = it)
            }
    }

    private suspend fun observeCallState(sharedFlow: SharedFlow<Call?>) {
        sharedFlow.collectLatest { call ->
            if (call == null) {
                // Kalium meldet das Ende mit null. Dieser Zeitpunkt ist der Abschluss, nicht ein späteres Lesen.
                if (sawLiveCall) recordCallEnded()
                return@collectLatest
            }
            val continuing = call.status == CallStatus.ESTABLISHED ||
                call.status == CallStatus.STILL_ONGOING ||
                call.status == CallStatus.CLOSED ||
                call.status == CallStatus.CLOSED_INTERNALLY
            if (!continuing) {
                sawLiveCall = false
                endedAtMillis = null
                endedTalkCaptured = false
                endedTalkDetail = null
            }
            callState = callState.copy(
                callStatus = call.status,
                callerName = call.callerName,
                isMuted = call.isMuted,
                isCameraOn = cameraFromSnapshot(call.isCameraOn),
                isCbrEnabled = call.isCbrEnabled && call.conversationType == Conversation.Type.OneOnOne,
                // Einmal verbunden, nicht wieder auf null setzen: sonst zeigt „Anruf beendet“ 00:00.
                // Ein neuer Anruf (Klingeln/Annehmen) fängt wieder bei null an.
                establishedTime = call.establishedTime ?: when (call.status) {
                    CallStatus.ESTABLISHED,
                    CallStatus.STILL_ONGOING,
                    CallStatus.CLOSED,
                    CallStatus.CLOSED_INTERNALLY -> callState.establishedTime
                    else -> null
                },
            )
            if (call.status == CallStatus.ESTABLISHED || call.status == CallStatus.STILL_ONGOING) {
                sawLiveCall = true
            }
            if (sawLiveCall && (call.status == CallStatus.CLOSED || call.status == CallStatus.CLOSED_INTERNALLY)) {
                recordCallEnded()
            }
        }
    }

    private fun recordCallEnded() {
        if (endedAtMillis == null) endedAtMillis = callClock()
    }

    /**
     * Gesprächsdauer aus Verbindungs- und Abschlusszeitpunkt. Weitere Aufrufe ändern sie nicht.
     * Null heißt: nie verbunden, oder der Abschluss steht noch nicht. Unter einer Sekunde: „00:00“.
     * Fehlen die lokalen Zeiten nach einer neuen Ansicht, zählt die Dauer des passenden Endereignisses.
     */
    fun captureEndedTalk(): String? {
        if (!endedTalkCaptured) {
            val end = endedAtMillis
            val established = callState.establishedTime?.toEpochMilliseconds()
            val detail = if (end != null && established != null) {
                novaHaloEndedTalkDuration(establishedTimeMillis = established, endedAtMillis = end)
            } else {
                restoredTalkDuration()
            }
            // Ohne Verbindungszeit nicht auf null einfrieren: das Endereignis kann die Dauer noch liefern.
            val settled = (end != null && established != null) || detail != null
            if (settled) {
                endedTalkCaptured = true
                endedTalkDetail = detail
            }
        }
        return endedTalkDetail
    }

    private fun restoredTalkDuration(): String? {
        val ended = lastEndedCall.value?.second
        val seconds = ended?.callDetails?.callDurationInSeconds ?: 0L
        // Ein noch laufender Anruf darf nicht die Dauer eines früheren Endereignisses zeigen.
        val matches = ended != null &&
            ended.conversationId == conversationId &&
            seconds > 0L &&
            !(sawLiveCall && endedAtMillis == null)
        return if (matches) {
            novaHaloEndedTalkDuration(establishedTimeMillis = null, endedAtMillis = 0L, restoredDurationSeconds = seconds)
        } else {
            null
        }
    }

    suspend fun awaitEndedTalkDetail(): String? = captureEndedTalk()

    fun hangUpCall() {
        if (callTermination != CallTermination.Live) return
        callTermination = CallTermination.Ending
        val done = hangUpCall.beginHangUp(conversationId)
        viewModelScope.launch {
            val ended = try {
                done.await()
            } catch (e: CancellationException) {
                throw e
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                appLogger.w("SharedCallingViewModel: hang up failed: ${e::class.simpleName}")
                false
            }
            if (callTermination != CallTermination.Ending) return@launch
            if (ended) {
                // Nach dem bestätigten Ende, nicht beim Tippen.
                recordCallEnded()
                captureEndedTalk()
                callTermination = CallTermination.Ended
                sendAction(SharedCallingViewActions.HungUpCall(conversationId))
            } else {
                callTermination = CallTermination.Live
            }
        }
    }

    /** Die Gegenseite hat aufgelegt. Der Anruf ist schon zu; Rückruf braucht kein lokales endCall mehr. */
    fun markRemoteEnded() {
        if (callTermination == CallTermination.Live) {
            recordCallEnded()
            captureEndedTalk()
            callTermination = CallTermination.Ended
        }
    }

    fun toggleSpeaker() {
        viewModelScope.launch {
            if (callState.isSpeakerOn) {
                appLogger.i("SharedCallingViewModel: turning off speaker..")
                callState = callState.copy(isSpeakerOn = false)
                turnLoudSpeakerOff()
            } else {
                appLogger.i("SharedCallingViewModel: turning on speaker..")
                callState = callState.copy(isSpeakerOn = true)
                turnLoudSpeakerOn()
            }
        }
    }

    fun flipCamera() {
        viewModelScope.launch {
            if (callState.isOnFrontCamera) {
                appLogger.i("SharedCallingViewModel: flipping to back facing camera..")
                callState = callState.copy(isOnFrontCamera = false)
                flipToBackCamera(conversationId)
            } else {
                appLogger.i("SharedCallingViewModel: flipping to front facing camera..")
                callState = callState.copy(isOnFrontCamera = true)
                flipToFrontCamera(conversationId)
            }
        }
    }

    fun toggleMute(isOnPreviewScreen: Boolean = false) {
        viewModelScope.launch {
            callState.isMuted?.let {
                if (it) {
                    appLogger.i("SharedCallingViewModel: un-muting call..")
                    callState = callState.copy(isMuted = false)
                    unMuteCall(conversationId, !isOnPreviewScreen)
                } else {
                    appLogger.i("SharedCallingViewModel: muting call..")
                    callState = callState.copy(isMuted = true)
                    muteCall(conversationId, !isOnPreviewScreen)
                }
            }
        }
    }

    fun toggleVideo() {
        viewModelScope.launch {
            val on = !callState.isCameraOn
            appLogger.i("SharedCallingViewModel: toggling video to $on..")
            pinnedCameraOn = on
            cameraWritePending = false
            callState = callState.copy(isCameraOn = on)
            updateVideoState(conversationId, if (on) VideoState.STARTED else VideoState.STOPPED)
        }
    }

    /**
     * „Mit Video“, bevor das Mikrofon erlaubt ist: nur merken, nichts an Kalium schicken.
     * Sonst bleibt [VideoState.STARTED] stehen, wenn die Mikrofonabfrage abbricht.
     */
    fun pinCamera(on: Boolean) {
        pinnedCameraOn = on
        cameraWritePending = true
        callState = callState.copy(isCameraOn = on)
    }

    /**
     * Kamera vor dem Annehmen festschreiben und erst danach [then] ausführen.
     * [on] muss die ausdrückliche Wahl sein: true nur nach „Mit Video“ und Kamera-Erlaubnis.
     * Der Schreibvorgang läuft immer. Sonst überspringt ein UI-Wert `false` das STOPPED,
     * und [com.wire.kalium.logic.feature.call.usecase.AnswerCallUseCase] liest danach ein
     * späteres Kalium-`isCameraOn` und startet Video ohne Videowahl.
     */
    fun setCameraThen(on: Boolean, then: () -> Unit) {
        viewModelScope.launch {
            writeCameraChoice(on)
            then()
        }
    }

    /** Wartet auf das Schreiben. Der Aufrufer verbraucht die Übergabe erst danach. */
    suspend fun writeCameraChoice(on: Boolean) {
        pinnedCameraOn = on
        callState = callState.copy(isCameraOn = on)
        appLogger.i("SharedCallingViewModel: setting video to $on before answering..")
        updateVideoState(conversationId, if (on) VideoState.STARTED else VideoState.STOPPED)
        cameraWritePending = false
    }

    private fun cameraFromSnapshot(snapshot: Boolean): Boolean {
        val pinned = pinnedCameraOn ?: return snapshot
        if (snapshot == pinned) {
            pinnedCameraOn = null
            return snapshot
        }
        return pinned
    }

    fun clearVideoPreview() {
        viewModelScope.launch {
            appLogger.i("SharedCallingViewModel: clearing video preview..")
            setVideoPreview(conversationId, PlatformView(null))
        }
    }

    fun setVideoPreview(view: View?) {
        viewModelScope.launch(dispatchers.default()) {
            appLogger.i("SharedCallingViewModel: setting video preview..")
            setVideoPreview(conversationId, PlatformView(null))
            setVideoPreview(conversationId, PlatformView(view))
        }
    }

    fun setUIRotation(@RotationValue rotation: Int) {
        appLogger.i("SharedCallingViewModel: setting UI rotation to $rotation..")
        viewModelScope.launch {
            setUIRotationUseCase(PlatformRotation(rotation))
        }
    }
}

sealed interface SharedCallingViewActions {
    data class HungUpCall(val conversationId: ConversationId) : SharedCallingViewActions
}

enum class CallTermination { Live, Ending, Ended }
