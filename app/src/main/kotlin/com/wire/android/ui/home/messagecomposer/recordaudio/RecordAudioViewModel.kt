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
package com.wire.android.ui.home.messagecomposer.recordaudio

import com.wire.android.di.ApplicationContext
import dev.zacsweers.metro.Inject

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.wire.android.appLogger
import com.wire.android.datastore.GlobalDataStore
import com.wire.android.media.audiomessage.AudioFocusHelper
import com.wire.android.media.audiomessage.AudioMediaPlayingState
import com.wire.android.media.audiomessage.AudioState
import com.wire.android.media.audiomessage.RecordAudioMessagePlayer
import com.wire.android.media.audiomessage.toWavesMask
import com.wire.android.ui.common.ActionsViewModel
import com.wire.android.ui.home.conversations.model.UriAsset
import com.wire.android.util.CurrentScreen
import com.wire.android.util.CurrentScreenManager
import com.wire.android.util.SUPPORTED_AUDIO_MIME_TYPE
import com.wire.android.util.dispatchers.DispatcherProvider
import com.wire.android.util.fileDateTime
import com.wire.android.util.fromNioPathToContentUri
import com.wire.android.util.getAudioLengthInMs
import com.wire.android.util.ui.UIText
import com.wire.kalium.logic.data.asset.KaliumFileSystem
import com.wire.kalium.logic.feature.asset.AudioNormalizedLoudnessBuilder
import com.wire.kalium.logic.feature.asset.GetAssetSizeLimitUseCase
import com.wire.kalium.logic.feature.call.usecase.ObserveEstablishedCallsUseCase
import com.wire.kalium.util.DateTimeUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.Path.Companion.toPath
import java.io.File
import java.io.IOException
import kotlin.io.path.deleteIfExists

@Suppress("TooManyFunctions", "LongParameterList")
class RecordAudioViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val recordAudioMessagePlayer: RecordAudioMessagePlayer,
    private val observeEstablishedCalls: ObserveEstablishedCallsUseCase,
    private val getAssetSizeLimit: GetAssetSizeLimitUseCase,
    private val generateAudioFileWithEffects: GenerateAudioFileWithEffectsUseCase,
    private val currentScreenManager: CurrentScreenManager,
    private val audioMediaRecorder: AudioMediaRecorder,
    private val globalDataStore: GlobalDataStore,
    private val audioNormalizedLoudnessBuilder: AudioNormalizedLoudnessBuilder,
    private val audioFocusHelper: AudioFocusHelper,
    private val dispatchers: DispatcherProvider,
    private val kaliumFileSystem: KaliumFileSystem
) : ActionsViewModel<RecordAudioViewActions>() {

    var state: RecordAudioState by mutableStateOf(RecordAudioState())
        private set

    private var hasOngoingCall: Boolean = false

    // stopRecording can be triggered several times at once (e.g. ON_STOP and going to background),
    // so stopping and releasing the recorder must not run concurrently
    private val stopRecorderMutex = Mutex()
    private var startInProgress = false

    private val infoMessage = MutableSharedFlow<UIText>()

    private val tag = "RecordAudioViewModel"

    fun getInfoMessage(): SharedFlow<UIText> = infoMessage.asSharedFlow()

    fun setApplyEffectsAndPlayAudio(enabled: Boolean) {
        setShouldApplyEffects(enabled = enabled)
        if (state.audioState.isPlaying()) {
            onPlayAudio()
        }
    }

    fun getPlayableAudioFile(): File? = state.effectsOutputFile
        ?.takeIf { state.shouldApplyEffects && it.isUsableAudioFile() }
        ?: state.originalOutputFile

    init {
        observeAudioPlayerState()
        observeEffectsCheckbox()

        viewModelScope.launch {
            launch {
                observeAudioFileSize()
            }
            launch {
                observeScreenState()
            }
            launch {
                observeUserIsInCall()
            }
        }
    }

    private suspend fun observeAudioFileSize() {
        audioMediaRecorder.getMaxFileSizeReached().collect { recordAudioDialogState ->
            stopRecording()
            state = state.copy(
                maxFileSizeReachedDialogState = recordAudioDialogState
            )
        }
    }

    private suspend fun observeUserIsInCall() {
        observeEstablishedCalls().collect {
            hasOngoingCall = it.isNotEmpty()
        }
    }

    private suspend fun observeScreenState() {
        currentScreenManager.observeCurrentScreen(viewModelScope).collect { currentScreen ->
            if (state.buttonState == RecordAudioButtonState.RECORDING &&
                currentScreen == CurrentScreen.InBackground
            ) {
                stopRecording()
            }
        }
    }

    private fun observeAudioPlayerState() {
        viewModelScope.launch {
            recordAudioMessagePlayer.audioMessageStateFlow.collect {
                state = state.copy(
                    audioState = it
                )
            }
        }
    }

    private fun observeEffectsCheckbox() {
        viewModelScope.launch {
            globalDataStore.isRecordAudioEffectsCheckboxEnabled().collect {
                state = state.copy(shouldApplyEffects = it)
            }
        }
    }

    fun startRecording() {
        if (hasOngoingCall) {
            viewModelScope.launch {
                infoMessage.emit(RecordAudioInfoMessageType.UnableToRecordAudioCall.uiText)
            }
        } else {
            audioFocusHelper.requestExclusive()
            viewModelScope.launch(dispatchers.default()) {
                val started = stopRecorderMutex.withLock {
                    // ignore a second start tap while the first one is still setting up
                    if (state.buttonState != RecordAudioButtonState.ENABLED || startInProgress) return@withLock null
                    startInProgress = true
                    try {
                        val assetSizeLimit = getAssetSizeLimit(false)
                        if (state.shouldApplyEffects && state.effectsOutputFile == null) {
                            state = state.copy(
                                effectsOutputFile = kaliumFileSystem
                                    .tempFilePath(getRecordingAudioEffectsFileName()).toFile()
                            )
                        }
                        audioMediaRecorder.setUp(assetSizeLimit)
                        val outputPath = audioMediaRecorder.originalOutputPath
                        if (outputPath != null && audioMediaRecorder.startRecording()) {
                            state = state.copy(
                                originalOutputFile = outputPath.toFile(),
                                buttonState = RecordAudioButtonState.RECORDING
                            )
                            true
                        } else {
                            audioMediaRecorder.release()
                            false
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        appLogger.e("[$tag] -> Starting the recorder failed: ${e.message}")
                        try {
                            audioMediaRecorder.release()
                        } catch (releaseError: Exception) {
                            appLogger.e("[$tag] -> Releasing the recorder failed: ${releaseError.message}")
                        }
                        false
                    } finally {
                        startInProgress = false
                    }
                }
                if (started == false) {
                    audioFocusHelper.abandonExclusive()
                    infoMessage.emit(RecordAudioInfoMessageType.UnableToRecordAudioError.uiText)
                }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun stopRecording() {
        audioFocusHelper.abandonExclusive()
        viewModelScope.launch(dispatchers.default()) {
            // Several triggers can stop (button, ON_STOP, background, dispose): finalize each recording once
            val wasRecording = stopRecorderMutex.withLock {
                val recording = state.buttonState == RecordAudioButtonState.RECORDING
                if (recording) {
                    appLogger.i("[$tag] -> Stopping audioMediaRecorder")
                    state = state.copy(
                        buttonState = RecordAudioButtonState.ENCODING,
                        audioState = state.audioState.copy(audioMediaPlayingState = AudioMediaPlayingState.Fetching)
                    )
                }
                try {
                    if (recording) audioMediaRecorder.stop()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    appLogger.e("[$tag] -> Stopping the recorder failed: ${e.message}")
                } finally {
                    // also on cancellation, so the microphone is never left claimed
                    appLogger.i("[$tag] -> Releasing audioMediaRecorder")
                    try {
                        audioMediaRecorder.release()
                    } catch (e: Exception) {
                        appLogger.e("[$tag] -> Releasing the recorder failed: ${e.message}")
                    }
                }
                recording
            }
            if (!wasRecording) return@launch

            val originalFile = state.originalOutputFile
            val effectsFile = state.effectsOutputFile
            if (originalFile == null) {
                appLogger.e("[$tag] -> No recording file")
                infoMessage.emit(RecordAudioInfoMessageType.UnableToRecordAudioError.uiText)
                state = state.copy(buttonState = RecordAudioButtonState.ENABLED, originalOutputFile = null)
                return@launch
            }
            if (state.shouldApplyEffects && effectsFile != null) {
                val effectsOk = try {
                    generateAudioFileWithEffects(
                        context = context,
                        originalFilePath = originalFile.path,
                        effectsFilePath = effectsFile.path
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // e.g. native effect library missing: keep the unfiltered recording
                    appLogger.e("[$tag] -> Applying audio effects failed: ${e.message}")
                    false
                }
                if (!effectsOk) deleteQuietly(effectsFile) // the unfiltered recording is played and sent
            }

            val playableAudioFile = getPlayableAudioFile()
            val totalTime = try {
                playableAudioFile?.let {
                    getAudioLengthInMs(dataPath = it.path.toPath(), mimeType = SUPPORTED_AUDIO_MIME_TYPE).toInt()
                } ?: 0
            } catch (e: Exception) {
                appLogger.e("[$tag] -> Could not read audio length: ${e.message}")
                0
            }
            val waves = try {
                playableAudioFile?.let { audioNormalizedLoudnessBuilder(it.path) }?.toWavesMask() ?: listOf()
            } catch (e: Exception) {
                appLogger.e("[$tag] -> Could not build waves: ${e.message}")
                listOf()
            }
            // The draft may have been discarded meanwhile
            if (state.buttonState == RecordAudioButtonState.ENCODING && state.originalOutputFile == originalFile) {
                state = state.copy(
                    buttonState = RecordAudioButtonState.READY_TO_SEND,
                    audioState = AudioState.DEFAULT.copy(totalTimeInMs = AudioState.TotalTimeInMs.Known(totalTime)),
                    wavesMask = waves
                )
            }
        }
    }

    fun showDiscardRecordingDialog() {
        when (state.buttonState) {
            RecordAudioButtonState.ENABLED -> sendAction(RecordAudioViewActions.Discarded)
            RecordAudioButtonState.RECORDING,
            RecordAudioButtonState.READY_TO_SEND,
            RecordAudioButtonState.ENCODING -> {
                state = state.copy(
                    discardDialogState = RecordAudioDialogState.Shown
                )
            }
        }
    }

    fun onDismissDiscardDialog() {
        state = state.copy(
            discardDialogState = RecordAudioDialogState.Hidden
        )
    }

    fun showPermissionsDeniedDialog() {
        state = state.copy(
            permissionsDeniedDialogState = RecordAudioDialogState.Shown
        )
    }

    fun onDismissPermissionsDeniedDialog() {
        state = state.copy(
            permissionsDeniedDialogState = RecordAudioDialogState.Hidden
        )
    }

    fun onDismissMaxFileSizeReachedDialog() {
        state = state.copy(
            maxFileSizeReachedDialogState = RecordAudioDialogState.Hidden
        )
    }

    @Suppress("TooGenericExceptionCaught")
    fun discardRecording() {
        viewModelScope.launch {
            // a running recording is stopped first, so nothing writes into the files that are deleted below
            stopRecorderMutex.withLock {
                if (state.buttonState == RecordAudioButtonState.RECORDING) {
                    state = state.copy(buttonState = RecordAudioButtonState.ENABLED)
                    audioFocusHelper.abandonExclusive()
                    try {
                        audioMediaRecorder.stop()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        appLogger.e("[$tag] -> Stopping the recorder failed: ${e.message}")
                    }
                    try {
                        audioMediaRecorder.release()
                    } catch (e: Exception) {
                        appLogger.e("[$tag] -> Releasing the recorder failed: ${e.message}")
                    }
                }
            }
            deleteQuietly(state.originalOutputFile)
            deleteQuietly(state.effectsOutputFile)
            try {
                recordAudioMessagePlayer.stop()
            } catch (e: Exception) {
                appLogger.w("[$tag] -> Could not stop preview player: ${e.message}")
            }
            state = state.copy(
                buttonState = RecordAudioButtonState.ENABLED,
                discardDialogState = RecordAudioDialogState.Hidden,
                originalOutputFile = null,
                effectsOutputFile = null
            )
            sendAction(RecordAudioViewActions.Discarded)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun sendRecording() {
        // Take the draft exactly once: a second tap (or a second caller) must not send or crash
        if (state.buttonState != RecordAudioButtonState.READY_TO_SEND) return
        val originalFile = state.originalOutputFile
        val effectsFile = state.effectsOutputFile
        val wavesMask = state.wavesMask
        val useEffects = state.shouldApplyEffects && effectsFile != null && effectsFile.isUsableAudioFile()
        val sourceFile = if (useEffects) effectsFile else originalFile
        state = state.copy(buttonState = RecordAudioButtonState.ENCODING, audioState = AudioState.DEFAULT)

        viewModelScope.launch {
            try {
                if (sourceFile == null || !sourceFile.isUsableAudioFile()) {
                    appLogger.e("[$tag] -> No usable recording to send")
                    infoMessage.emit(RecordAudioInfoMessageType.UnableToRecordAudioError.uiText)
                    resetAfterFailedSend()
                    return@launch
                }
                try {
                    recordAudioMessagePlayer.stop()
                } catch (e: Exception) {
                    appLogger.w("[$tag] -> Could not stop preview player: ${e.message}")
                }

                val didSucceed = audioMediaRecorder.convertWavToM4a(sourceFile.toString())
                val m4aPath = audioMediaRecorder.m4aOutputPath

                val uriAsset = if (didSucceed && m4aPath != null) {
                    UriAsset(
                        uri = context.fromNioPathToContentUri(nioPath = m4aPath.toNioPath()),
                        mimeType = "audio/mp4",
                        saveToDeviceIfInvalid = false,
                        audioWavesMask = wavesMask
                    )
                } else {
                    // Fall back to the recorded WAV (kept on disk) instead of losing the message
                    appLogger.w("[$tag] -> M4A conversion failed, sending WAV")
                    UriAsset(
                        uri = context.fromNioPathToContentUri(nioPath = sourceFile.toPath()),
                        mimeType = "audio/wav",
                        saveToDeviceIfInvalid = false,
                        audioWavesMask = wavesMask
                    )
                }

                // Only delete what is no longer needed: the WAV that is sent must stay until it was copied
                deleteQuietly(if (useEffects) originalFile else effectsFile)
                if (didSucceed) deleteQuietly(sourceFile)

                if (state.buttonState != RecordAudioButtonState.ENCODING) {
                    // discarded while encoding: do not send
                    appLogger.i("[$tag] -> Recording was discarded while encoding, not sending")
                    return@launch
                }
                state = state.copy(originalOutputFile = null, effectsOutputFile = null)
                sendAction(RecordAudioViewActions.Recorded(uriAsset = uriAsset))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                appLogger.e("[$tag] -> Sending the audio message failed: ${e.message}", throwable = e)
                infoMessage.emit(RecordAudioInfoMessageType.UnableToRecordAudioError.uiText)
                resetAfterFailedSend()
            }
        }
    }

    // Keep the recording so the user can try again
    private fun resetAfterFailedSend() {
        state = state.copy(
            buttonState = if (state.originalOutputFile != null) RecordAudioButtonState.READY_TO_SEND else RecordAudioButtonState.ENABLED
        )
    }

    private fun File.isUsableAudioFile(): Boolean = exists() && length() > AudioMediaRecorder.HEADER_SIZE

    private fun deleteQuietly(file: File?) {
        try {
            file?.toPath()?.deleteIfExists()
        } catch (e: IOException) {
            appLogger.e("[$tag] -> Couldn't delete audio file")
        }
    }

    fun onPlayAudio() {
        getPlayableAudioFile()?.let { audioFile ->
            viewModelScope.launch {
                recordAudioMessagePlayer.playAudio(
                    audioFile = audioFile
                )
            }
        }
    }

    fun onSliderPositionChange(position: Int) {
        viewModelScope.launch {
            recordAudioMessagePlayer.setPosition(
                position = position
            )
        }
    }

    fun setShouldApplyEffects(enabled: Boolean) {
        viewModelScope.launch {
            globalDataStore.setRecordAudioEffectsCheckboxEnabled(enabled)
            if (enabled && state.effectsOutputFile == null) {
                val effectsFile = kaliumFileSystem
                    .tempFilePath(getRecordingAudioEffectsFileName()).toFile()
                if (state.buttonState == RecordAudioButtonState.READY_TO_SEND) {
                    state = state.copy(
                        buttonState = RecordAudioButtonState.ENCODING,
                        audioState = state.audioState.copy(audioMediaPlayingState = AudioMediaPlayingState.Fetching)
                    )

                    val original = state.originalOutputFile
                    val effectsFailed = try {
                        original == null || !generateAudioFileWithEffects(
                            context = context,
                            originalFilePath = original.path,
                            effectsFilePath = effectsFile.path
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        appLogger.e("[$tag] -> Applying audio effects failed: ${e.message}")
                        true
                    }
                    if (state.buttonState != RecordAudioButtonState.ENCODING || state.originalOutputFile != original) {
                        // discarded or sent meanwhile
                        deleteQuietly(effectsFile)
                        return@launch
                    }
                    if (effectsFailed) {
                        deleteQuietly(effectsFile)
                        // effects could not be produced: keep the unfiltered recording ready to send
                        state = state.copy(buttonState = RecordAudioButtonState.READY_TO_SEND, shouldApplyEffects = false)
                        return@launch
                    }

                    state = state.copy(
                        effectsOutputFile = effectsFile,
                        buttonState = RecordAudioButtonState.READY_TO_SEND,
                        audioState = AudioState(
                            audioMediaPlayingState = AudioMediaPlayingState.Stopped,
                            currentPositionInMs = 0,
                            AudioState.TotalTimeInMs.Known(
                                runCatching {
                                    getAudioLengthInMs(
                                        dataPath = effectsFile.path.toPath(),
                                        mimeType = SUPPORTED_AUDIO_MIME_TYPE
                                    ).toInt()
                                }.getOrDefault(0)
                            ),
                        ),
                        wavesMask = state.wavesMask,
                        shouldApplyEffects = true
                    )
                } else {
                    state = state.copy(
                        effectsOutputFile = effectsFile,
                        shouldApplyEffects = true
                    )
                }
            } else {
                state = state.copy(
                    shouldApplyEffects = enabled
                )
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        recordAudioMessagePlayer.close()
    }

    companion object {
        fun getRecordingAudioEffectsFileName(): String = "wire-audio-${DateTimeUtil.currentInstant().fileDateTime()}-filter.wav"
    }
}

sealed interface RecordAudioViewActions {
    data object Discarded : RecordAudioViewActions
    data class Recorded(val uriAsset: UriAsset) : RecordAudioViewActions
}
