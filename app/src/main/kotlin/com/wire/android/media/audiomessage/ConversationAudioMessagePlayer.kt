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
package com.wire.android.media.audiomessage

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaPlayer.SEEK_CLOSEST_SYNC
import android.net.Uri
import com.wire.android.appLogger
import com.wire.android.di.ApplicationScope
import com.wire.android.di.KaliumCoreLogic
import com.wire.android.services.ServicesManager
import com.wire.android.ui.common.R as commonR
import com.wire.android.util.dispatchers.DispatcherProvider
import com.wire.android.util.extension.intervalFlow
import com.wire.android.util.ui.UIText
import com.wire.kalium.common.error.StorageFailure
import com.wire.kalium.logic.CoreLogic
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.message.Message
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.asset.MessageAssetResult
import com.wire.kalium.logic.feature.message.GetNextAudioMessageInConversationUseCase
import com.wire.kalium.logic.feature.message.GetSenderNameByMessageIdUseCase
import com.wire.kalium.logic.feature.message.ObserveMessageByIdUseCase
import com.wire.kalium.logic.feature.session.CurrentSessionResult
import com.wire.android.di.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.SingleIn

@SingleIn(AppScope::class)
@Suppress("TooManyFunctions")
class ConversationAudioMessagePlayer
@Inject constructor(
    @ApplicationContext private val context: Context,
    private val audioMediaPlayer: MediaPlayer,
    private val servicesManager: Lazy<ServicesManager>,
    private val audioFocusHelper: AudioFocusHelper,
    @KaliumCoreLogic private val coreLogic: CoreLogic,
    @ApplicationScope private val scope: CoroutineScope,
    private val dispatchers: DispatcherProvider,
) {
    private companion object {
        const val UPDATE_POSITION_INTERVAL_IN_MS = 1000L
    }

    init {
        audioMediaPlayer.setOnCompletionListener {
            val completedGeneration = startedGeneration
            scope.launch { onPlaybackCompleted(completedGeneration) }
        }

        audioFocusHelper.setListener(
            onPauseCurrentAudio = {
                val focusOwner = focusGeneration
                control { if (focusOwner == generation) pauseCurrentAudioMessageLocked() }
            },
            onResumeCurrentAudio = {
                val focusOwner = focusGeneration
                control { if (focusOwner == generation) resumeCurrentAudioMessageLocked() }
            }
        )
    }

    /**
     * Every command that touches [audioMediaPlayer], the playing service, the audio focus or [currentAudioMessageId]
     * runs while holding this lock. The lock is fair, so commands run in the order they were issued.
     * Waiting for an asset happens outside of the lock and is followed by a [generation] check.
     */
    private val controlMutex = Mutex()

    /** Bumped by every new play request and every stop. A step that started for an older generation does nothing. */
    @Volatile
    private var generation = 0L

    /** Generation whose playback was started on [audioMediaPlayer], read by the completion callback. */
    @Volatile
    private var startedGeneration = -1L

    /** Generation that requested the audio focus, read by the focus callbacks. */
    @Volatile
    private var focusGeneration = -1L

    /** Generation paused by a loss of audio focus; only this one is resumed when the focus comes back. */
    private var pausedByFocusGeneration = -1L

    private var currentUserId: UserId? = null

    /** Runs [block] under the control lock without blocking the caller; commands keep the order of the calls. */
    private fun control(block: suspend () -> Unit) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) { controlMutex.withLock { block() } }
    }

    private var audioMessageStateHistory: Map<MessageIdWrapper, AudioState> = emptyMap()
    @Volatile
    private var currentAudioMessageId: MessageIdWrapper? = null

    /**
     * Runs [block] (the playing service stopping itself) only while nothing is fetching, playing or paused, under the
     * control lock: a play request waits until [block] is done, so its own service start comes after this stop.
     * Returns whether [block] ran.
     */
    /** Runs [block] under the control lock only while [conversationId]/[messageId] is still the current message. */
    suspend fun runIfCurrent(conversationId: ConversationId, messageId: String, block: () -> Unit): Boolean =
        controlMutex.withLock {
            if (currentAudioMessageId == MessageIdWrapper(conversationId, messageId)) {
                block()
                true
            } else {
                false
            }
        }

    suspend fun runIfIdle(block: () -> Unit): Boolean = runIfIdleElse(idle = block, busy = {})

    /**
     * Runs [idle] or [busy] under the control lock, decided by whether a message is still current. Deciding and acting in
     * one lock keeps a leave (which stops the service under the same lock) from slipping in between the two.
     */
    suspend fun runIfIdleElse(idle: () -> Unit, busy: () -> Unit): Boolean = controlMutex.withLock {
        if (currentAudioMessageId == null) {
            idle()
            true
        } else {
            busy()
            false
        }
    }
    private var deletionObserverJob: Job? = null

    private val audioMessageStateUpdate = MutableSharedFlow<AudioMediaPlayerStateUpdate>(
        onBufferOverflow = BufferOverflow.SUSPEND
    )

    private val _audioSpeed = MutableStateFlow<AudioSpeed>(AudioSpeed.NORMAL)
    val audioSpeed: Flow<AudioSpeed> = _audioSpeed.onStart { emit(_audioSpeed.value) }

    private val seekToAudioPosition = MutableSharedFlow<Pair<MessageIdWrapper, Int>>(
        onBufferOverflow = BufferOverflow.SUSPEND
    )

    private val positionCheckTrigger = MutableSharedFlow<Unit>()

    // MediaPlayer API does not have any mechanism that would inform as about the currentPosition,
    // in a callback manner, therefore we need to create a timer manually that ticks every UPDATE_POSITION_INTERVAL_IN_MS
    // and emits the current position
    private val mediaPlayerPosition = positionCheckTrigger
        .map {
            currentAudioMessageId?.let {
                audioMessageStateHistory[it]?.let { state -> state.isPlaying() }
            } ?: false
        }
        .distinctUntilChanged()
        .flatMapLatest { isAnythingPlaying ->
            if (isAnythingPlaying) {
                intervalFlow(UPDATE_POSITION_INTERVAL_IN_MS)
                    .conflate()
                    .map {
                        if (audioMediaPlayer.isPlaying) {
                            currentAudioMessageId to audioMediaPlayer.currentPosition
                        } else {
                            null
                        }
                    }
                    .filterNotNull()
                    .distinctUntilChanged()
            } else {
                // no need for tick-tack checking if there no playing message
                emptyFlow<Pair<MessageIdWrapper, Int>>()
            }
        }

    private val positionChangedUpdate = merge(mediaPlayerPosition, seekToAudioPosition)
        .map { (messageId, position) ->
            messageId?.let {
                AudioMediaPlayerStateUpdate.PositionChangeUpdate(it.conversationId, it.messageId, position)
            }
        }.filterNotNull()

    // Flow collecting the audio message state updates as well as the audio message position
    // updates, the collected values are then put into the map holding the state for each individual audio message.
    // The audio message position can be either updated by the user manually by for example a Slider component or by the player itself.
    val observableAudioMessagesState: Flow<Map<MessageIdWrapper, AudioState>> =
        merge(positionChangedUpdate, audioMessageStateUpdate).map { audioMessageStateUpdate ->
            val messageIdKey =
                MessageIdWrapper(audioMessageStateUpdate.conversationId, audioMessageStateUpdate.messageId)
            val currentState = audioMessageStateHistory.getOrDefault(
                messageIdKey,
                AudioState.DEFAULT
            )

            when (audioMessageStateUpdate) {
                is AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate -> {
                    audioMessageStateHistory = audioMessageStateHistory.toMutableMap().apply {
                        put(
                            messageIdKey,
                            currentState.copy(audioMediaPlayingState = audioMessageStateUpdate.audioMediaPlayingState)
                        )
                    }
                    positionCheckTrigger.emit(Unit)
                }

                is AudioMediaPlayerStateUpdate.PositionChangeUpdate -> {
                    audioMessageStateHistory = audioMessageStateHistory.toMutableMap().apply {
                        put(
                            messageIdKey,
                            currentState.copy(currentPositionInMs = audioMessageStateUpdate.position)
                        )
                    }
                }

                is AudioMediaPlayerStateUpdate.TotalTimeUpdate -> {
                    audioMessageStateHistory = audioMessageStateHistory.toMutableMap().apply {
                        put(
                            messageIdKey,
                            currentState.copy(
                                totalTimeInMs = AudioState.TotalTimeInMs.Known(audioMessageStateUpdate.totalTimeInMs)
                            )
                        )
                    }
                }
            }

            audioMessageStateHistory
        }.shareIn(scope, SharingStarted.WhileSubscribed(), 1)
            .onStart { emit(audioMessageStateHistory) }

    // Flow contains currently playing or last paused Audio message date.
    // If there is such a message state is PlayingAudioMessageState.Some,
    // PlayingAudioMessageState.None otherwise
    val playingAudioMessageFlow: Flow<PlayingAudioMessage> = observableAudioMessagesState
        .scan(PlayingAudioMessage.None as PlayingAudioMessage) { prevState, statesHistory ->
            val currentMessageId = currentAudioMessageId
            val state = currentMessageId?.let { statesHistory[it] }

            when {
                (state?.isPlayingOrPausedOrFetching() != true) -> PlayingAudioMessage.None

                (prevState is PlayingAudioMessage.Some && prevState.messageId == currentMessageId.messageId) ->
                    // no need to request Sender name if we already have it
                    PlayingAudioMessage.Some(
                        conversationId = currentMessageId.conversationId,
                        messageId = currentMessageId.messageId,
                        authorName = prevState.authorName,
                        state = state
                    )

                else -> {
                    val authorName = getSenderNameByMessageId(currentMessageId.conversationId, currentMessageId.messageId)
                        ?.let { UIText.DynamicString(it) }
                        ?: UIText.StringResource(commonR.string.username_unavailable_label)

                    PlayingAudioMessage.Some(
                        conversationId = currentMessageId.conversationId,
                        messageId = currentMessageId.messageId,
                        authorName = authorName,
                        state = state,
                    )
                }
            }
        }
        .shareIn(scope, SharingStarted.WhileSubscribed(), 1)
        // The replayed value can be older than a stop that happened while nobody collected (e.g. leaving the chat).
        // A message that is no longer the current one is never shown as playing or paused.
        .map { shown ->
            val current = currentAudioMessageId
            if (shown is PlayingAudioMessage.Some &&
                (current == null || current != MessageIdWrapper(shown.conversationId, shown.messageId))
            ) {
                PlayingAudioMessage.None
            } else {
                shown
            }
        }

    suspend fun playAudio(
        conversationId: ConversationId,
        messageId: String
    ) {
        val request = controlMutex.withLock { beginPlayRequestLocked(conversationId, messageId) } ?: return
        finishPlayRequest(request)
    }

    /**
     * Changes the speed of [messageId] only while it is the started message: a tap that arrives after a stop (e.g. the
     * chat was left at the same moment) must neither touch the reset native player nor change another message.
     */
    suspend fun setSpeed(conversationId: ConversationId, messageId: String, speed: AudioSpeed) {
        controlMutex.withLock {
            if (isStarted(MessageIdWrapper(conversationId, messageId))) setSpeedLocked(speed)
        }
    }

    private suspend fun setSpeedLocked(speed: AudioSpeed) {
        val currentParams = audioMediaPlayer.playbackParams
        audioMediaPlayer.playbackParams = currentParams.setSpeed(speed.value)
        updateSpeedFlow()
    }

    suspend fun forceToStopCurrentAudioMessage() {
        controlMutex.withLock { forceToStopCurrentAudioMessageLocked() }
    }

    private suspend fun forceToStopCurrentAudioMessageLocked() {
        stopCurrentAudioMessageLocked()
        servicesManager.value.stopPlayingAudioMessageService()
        audioFocusHelper.abandon()
    }

    suspend fun resumeOrPauseCurrentAudioMessage() {
        controlMutex.withLock {
            currentAudioMessageId?.let { (conversationId, messageId) ->
                resumeOrPauseLocked(conversationId, messageId)
            }
        }
    }

    /**
     * The chat [conversationId] of [accountId] was left (it is no longer on any navigation stack).
     * Stops a playing, paused or still fetching message of that chat. Does not wait, so navigation never blocks.
     */
    fun onChatLeft(accountId: UserId, conversationId: ConversationId) {
        control {
            val current = currentAudioMessageId ?: return@control
            if (current.conversationId != conversationId) return@control
            if (currentUserId != null && currentUserId != accountId) return@control
            forceToStopCurrentAudioMessageLocked()
        }
    }

    /** Stops whatever is playing, e.g. when the app task was removed from recents. Does not wait. */
    fun stopAll() {
        control { if (currentAudioMessageId != null) forceToStopCurrentAudioMessageLocked() }
    }

    private class PlayRequest(
        val generation: Long,
        val userId: UserId,
        val conversationId: ConversationId,
        val messageId: String,
        val position: Int?,
    )

    /**
     * First half of a play request, under the lock: toggles the current message, or stops it and registers the new one.
     * Returns the request to fetch and start, or null when nothing more is to do.
     */
    private suspend fun beginPlayRequestLocked(conversationId: ConversationId, messageId: String): PlayRequest? {
        val isRequestedAudioMessageCurrentlyPlaying = currentAudioMessageId == MessageIdWrapper(conversationId, messageId)
        if (isRequestedAudioMessageCurrentlyPlaying) {
            resumeOrPauseLocked(conversationId, messageId)
            return null
        }
        stopCurrentAudioMessageLocked()
        val position = previouslyResumedPosition(conversationId, messageId)
        val requestGeneration = ++generation
        currentAudioMessageId = MessageIdWrapper(conversationId, messageId)

        val currentAccountResult = coreLogic.getGlobalScope().session.currentSession()
        if (currentAccountResult !is CurrentSessionResult.Success) {
            currentAudioMessageId = null
            return null
        }
        val userId = currentAccountResult.accountInfo.userId
        currentUserId = userId

        observeAudioMessageDeletion(userId, conversationId, messageId)

        audioMessageStateUpdate.emit(
            AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(conversationId, messageId, AudioMediaPlayingState.Fetching)
        )
        return PlayRequest(requestGeneration, userId, conversationId, messageId, position)
    }

    /** Second half of a play request: waits for the asset without the lock, then starts it only if still requested. */
    private suspend fun finishPlayRequest(request: PlayRequest) {
        val result = getAssetMessage(request.userId, request.conversationId, request.messageId)
        controlMutex.withLock {
            if (request.generation != generation) {
                // superseded or stopped while fetching: only settle the state of that message, never touch the player
                if (currentAudioMessageId == MessageIdWrapper(request.conversationId, request.messageId)) return@withLock
                val settledState = if (result is MessageAssetResult.Success) {
                    AudioMediaPlayingState.SuccessfulFetching
                } else {
                    AudioMediaPlayingState.Failed
                }
                audioMessageStateUpdate.emit(
                    AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(request.conversationId, request.messageId, settledState)
                )
                return@withLock
            }
            when (result) {
                is MessageAssetResult.Success -> {
                    audioMessageStateUpdate.emit(
                        AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(
                            request.conversationId,
                            request.messageId,
                            AudioMediaPlayingState.SuccessfulFetching
                        )
                    )
                    try {
                        startPlayback(
                            request.generation,
                            request.conversationId,
                            request.messageId,
                            result.decodedAssetPath.toString(),
                            request.position
                        )
                    } catch (e: IllegalStateException) {
                        onPlaybackStartFailed(request.conversationId, request.messageId, e)
                    } catch (e: IOException) {
                        onPlaybackStartFailed(request.conversationId, request.messageId, e)
                    }
                }

                is MessageAssetResult.Failure -> {
                    audioMessageStateUpdate.emit(
                        AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(
                            request.conversationId,
                            request.messageId,
                            AudioMediaPlayingState.Failed
                        )
                    )
                    // nothing plays any more (e.g. the next message of an autoplay failed): drop service and focus too
                    generation++
                    currentAudioMessageId = null
                    deletionObserverJob?.cancel()
                    servicesManager.value.stopPlayingAudioMessageService()
                    audioFocusHelper.abandon()
                }
            }
        }
    }

    private suspend fun startPlayback(
        requestGeneration: Long,
        conversationId: ConversationId,
        messageId: String,
        assetPath: String,
        position: Int?
    ) {
        // the player may not be idle here (e.g. a previous stop was skipped while fetching, or another play request
        // for the same message finished first), and setDataSource throws unless the player is idle, so always reset first
        audioMediaPlayer.reset()
        audioMediaPlayer.setDataSource(context, Uri.parse(assetPath))
        audioMediaPlayer.prepare()

        if (position != null) audioMediaPlayer.seekTo(position)

        focusGeneration = requestGeneration
        audioFocusHelper.request()
        startedGeneration = requestGeneration
        audioMediaPlayer.start()

        setSpeedLocked(_audioSpeed.value)

        audioMessageStateUpdate.emit(
            AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(conversationId, messageId, AudioMediaPlayingState.Playing)
        )

        servicesManager.value.startPlayingAudioMessageService()

        audioMessageStateUpdate.emit(
            AudioMediaPlayerStateUpdate.TotalTimeUpdate(conversationId, messageId, audioMediaPlayer.duration)
        )
    }

    private suspend fun onPlaybackStartFailed(conversationId: ConversationId, messageId: String, error: Exception) {
        appLogger.e("ConversationAudioMessagePlayer: failed to start playback: ${error.message}")
        audioMediaPlayer.reset()
        audioFocusHelper.abandon()
        audioMessageStateUpdate.emit(
            AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(conversationId, messageId, AudioMediaPlayingState.Failed)
        )
        if (currentAudioMessageId == MessageIdWrapper(conversationId, messageId)) currentAudioMessageId = null
    }

    // stops the playback when the currently played message gets deleted, no matter if locally, remotely or by self-deletion
    private fun observeAudioMessageDeletion(userId: UserId, conversationId: ConversationId, messageId: String) {
        deletionObserverJob?.cancel()
        deletionObserverJob = scope.launch {
            coreLogic.getSessionScope(userId).messages.observeMessageById(conversationId, messageId)
                .firstOrNull { it.isDeleted() } ?: return@launch
            controlMutex.withLock {
                if (currentAudioMessageId == MessageIdWrapper(conversationId, messageId)) {
                    forceToStopCurrentAudioMessageLocked()
                }
            }
        }
    }

    private fun ObserveMessageByIdUseCase.Result.isDeleted(): Boolean = when (this) {
        is ObserveMessageByIdUseCase.Result.Success ->
            (message as? Message.Standalone)?.visibility.let { it != null && it != Message.Visibility.VISIBLE }
        is ObserveMessageByIdUseCase.Result.Failure -> cause == StorageFailure.DataNotFound
    }

    suspend fun setPosition(conversationId: ConversationId, messageId: String, position: Int) {
        controlMutex.withLock {
            val currentAudioState = audioMessageStateHistory[MessageIdWrapper(conversationId, messageId)]
            val isAudioMessageCurrentlyPlaying = currentAudioMessageId == MessageIdWrapper(conversationId, messageId)

            if (currentAudioState != null && isAudioMessageCurrentlyPlaying && isStarted(MessageIdWrapper(conversationId, messageId))) {
                audioMediaPlayer.seekTo(position.toLong(), SEEK_CLOSEST_SYNC)
            }
        }

        seekToAudioPosition.emit(MessageIdWrapper(conversationId, messageId) to position)
    }

    suspend fun preloadAudioMessage(conversationId: ConversationId, messageId: String) {
        val currentAccountResult = coreLogic.getGlobalScope().session.currentSession()
        if (currentAccountResult is CurrentSessionResult.Success) {
            val userId = currentAccountResult.accountInfo.userId
            getAssetMessage(userId, conversationId, messageId)
        }
    }

    /** Only a message whose playback was started (playing or paused) may be paused or resumed on the player. */
    private fun isStarted(id: MessageIdWrapper): Boolean = startedGeneration == generation && currentAudioMessageId == id

    private suspend fun resumeOrPauseLocked(conversationId: ConversationId, messageId: String) {
        if (!isStarted(MessageIdWrapper(conversationId, messageId))) return
        if (audioMediaPlayer.isPlaying) {
            pause(conversationId, messageId)
            pausedByFocusGeneration = -1L
            audioFocusHelper.abandon()
        } else {
            focusGeneration = generation
            audioFocusHelper.request()
            resume(conversationId, messageId)
        }
    }

    private suspend fun pauseCurrentAudioMessageLocked() {
        currentAudioMessageId?.let {
            if (isStarted(it) && audioMediaPlayer.isPlaying) {
                pause(it.conversationId, it.messageId)
                pausedByFocusGeneration = generation
            }
        }
    }

    private suspend fun resumeCurrentAudioMessageLocked() {
        currentAudioMessageId?.let {
            if (isStarted(it) && pausedByFocusGeneration == generation) {
                pausedByFocusGeneration = -1L
                resume(it.conversationId, it.messageId)
            }
        }
    }

    /**
     * Stops the current message. A message that is still fetching is dropped without touching the player:
     * the new generation keeps its pending start from running.
     */
    private suspend fun stopCurrentAudioMessageLocked() {
        val current = currentAudioMessageId ?: return
        generation++
        if (startedGeneration == generation - 1) {
            stop(current.conversationId, current.messageId)
        } else {
            currentAudioMessageId = null
            audioMessageStateUpdate.emit(
                AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(
                    current.conversationId,
                    current.messageId,
                    AudioMediaPlayingState.Stopped
                )
            )
        }
        startedGeneration = -1L
    }

    private val getAssetMessageMutex = Mutex()
    private val getAssetMessageDeferredMap = mutableMapOf<GetAssetMessageKey, Deferred<MessageAssetResult>>()

    private suspend fun getAssetMessage(
        userId: UserId,
        conversationId: ConversationId,
        messageId: String,
    ): MessageAssetResult = withContext(dispatchers.io()) {
        val key = GetAssetMessageKey(userId, conversationId, messageId)
        getAssetMessageMutex.withLock {
            // keep deferred in the map to prevent multiple calls to the same asset at the same time, instead just reuse the existing one
            val deferredResult = getAssetMessageDeferredMap[key]
            // if no deferred exists or the existing one is already completed with failure, create a new one
            if (deferredResult == null || (deferredResult.isCompleted && deferredResult.getCompleted() is MessageAssetResult.Failure)) {
                coreLogic.getSessionScope(userId).messages.getAssetMessage(conversationId, messageId).also {
                    getAssetMessageDeferredMap[key] = it
                }
            } else {
                deferredResult
            }
        }.await().let { result ->
            // if deferred is completed successfully but the file does not exist, then remove and retry the call
            // this is to handle the case when the file has been uploaded and the file name has changed from temporary to proper one
            if (result is MessageAssetResult.Success && !result.decodedAssetPath.toFile().exists()) {
                getAssetMessageMutex.withLock {
                    coreLogic.getSessionScope(userId).messages.getAssetMessage(conversationId, messageId).also {
                        getAssetMessageDeferredMap[key] = it
                    }
                }.await()
            } else {
                result
            }
        }
    }

    private suspend fun resume(conversationId: ConversationId, messageId: String) {
        audioMediaPlayer.start()
        updateSpeedFlow()

        audioMessageStateUpdate.emit(
            AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(conversationId, messageId, AudioMediaPlayingState.Playing)
        )
        servicesManager.value.startPlayingAudioMessageService()
    }

    private suspend fun pause(conversationId: ConversationId, messageId: String) {
        audioMediaPlayer.pause()

        audioMessageStateUpdate.emit(
            AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(conversationId, messageId, AudioMediaPlayingState.Paused)
        )
    }

    private suspend fun stop(conversationId: ConversationId, messageId: String) {
        audioMediaPlayer.reset()
        // cleared first, so every display reading the playing message sees the stop at once
        currentAudioMessageId = null

        audioMessageStateUpdate.emit(
            AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(conversationId, messageId, AudioMediaPlayingState.Stopped)
        )

        audioMessageStateUpdate.emit(
            AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(conversationId, messageId, AudioMediaPlayingState.Completed)
        )

        seekToAudioPosition.emit(MessageIdWrapper(conversationId, messageId) to 0)
    }

    private suspend fun updateSpeedFlow() {
        val currentSpeed = AudioSpeed.fromFloat(audioMediaPlayer.playbackParams.speed)
        _audioSpeed.emit(currentSpeed)
    }

    /**
     * Completion of the playback started for [completedGeneration]: plays the next audio message or stops.
     * The lookup of the next message runs outside of the lock; its result is applied only if nothing changed meanwhile.
     */
    private suspend fun onPlaybackCompleted(completedGeneration: Long) {
        fun stillCompleted(id: MessageIdWrapper) = completedGeneration == generation &&
            startedGeneration == generation && currentAudioMessageId == id

        val completed = controlMutex.withLock {
            currentAudioMessageId?.takeIf { stillCompleted(it) && !audioMediaPlayer.isPlaying }
        } ?: return
        val nextMessageId = nextAudioMessageId(completed)
        val request = controlMutex.withLock {
            if (!stillCompleted(completed)) return
            if (nextMessageId == null) {
                forceToStopCurrentAudioMessageLocked()
                return
            }
            beginPlayRequestLocked(completed.conversationId, nextMessageId)
        } ?: return
        finishPlayRequest(request)
    }

    private suspend fun nextAudioMessageId(current: MessageIdWrapper): String? {
        val currentAccountResult = coreLogic.getGlobalScope().session.currentSession()
        if (currentAccountResult !is CurrentSessionResult.Success) return null
        val nextAudio = coreLogic
            .getSessionScope(currentAccountResult.accountInfo.userId)
            .messages
            .getNextAudioMessageInConversation(current.conversationId, current.messageId)
        return (nextAudio as? GetNextAudioMessageInConversationUseCase.Result.Success)?.messageId
    }

    private suspend fun getSenderNameByMessageId(conversationId: ConversationId, messageId: String): String? {
        val currentAccountResult = coreLogic.getGlobalScope().session.currentSession()
        if (currentAccountResult is CurrentSessionResult.Failure) return null

        val senderNameResult = coreLogic
            .getSessionScope((currentAccountResult as CurrentSessionResult.Success).accountInfo.userId)
            .messages
            .getSenderNameByMessageId(conversationId, messageId)

        return if (senderNameResult is GetSenderNameByMessageIdUseCase.Result.Success) senderNameResult.name else null
    }

    private fun previouslyResumedPosition(conversationId: ConversationId, requestedAudioMessageId: String): Int? {
        return audioMessageStateHistory[MessageIdWrapper(conversationId, requestedAudioMessageId)]?.run {
            if (audioMediaPlayingState == AudioMediaPlayingState.Completed) {
                0
            } else {
                currentPositionInMs
            }
        }
    }

    internal fun clear() {
        control {
            deletionObserverJob?.cancel()
            generation++
            startedGeneration = -1L
            audioMediaPlayer.reset()
            currentAudioMessageId = null
            currentUserId = null
            audioMessageStateHistory = emptyMap()
            servicesManager.value.stopPlayingAudioMessageService()
        }
    }

    data class MessageIdWrapper(val conversationId: ConversationId, val messageId: String)
}

typealias GetAssetMessageKey = Triple<UserId, ConversationId, String>
