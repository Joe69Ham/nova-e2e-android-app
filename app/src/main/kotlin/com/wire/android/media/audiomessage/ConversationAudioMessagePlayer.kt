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
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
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
import java.util.concurrent.ConcurrentHashMap
import kotlin.jvm.Volatile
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
            val finished = activePlayback ?: return@setOnCompletionListener
            scope.launch {
                val nextMessageId = findNextAudioMessageId(finished)
                playerMutex.withLock {
                    // The search suspends. Leaving the chat, or a newer play, must win.
                    if (!isCurrent(finished)) return@withLock
                    if (nextMessageId == null) {
                        invalidatedGenerations.add(finished.generation)
                        haltPlayback(finished)
                        releaseForeground(finished)
                    } else {
                        val next = PlaybackInstance(
                            message = MessageIdWrapper(finished.message.conversationId, nextMessageId),
                            generation = newGeneration(),
                        )
                        assignPlayback(next)
                        playAudioMessage(next, previouslyResumedPosition(next.message.conversationId, next.message.messageId))
                    }
                }
            }
        }

        audioFocusHelper.setListener(
            onPauseCurrentAudio = { scope.launch { playerMutex.withLock { pauseCurrentAudioMessage() } } },
            onResumeCurrentAudio = { scope.launch { playerMutex.withLock { resumeCurrentAudioMessage() } } }
        )
    }

    private var audioMessageStateHistory: Map<MessageIdWrapper, AudioState> = emptyMap()

    @Volatile
    private var currentAudioMessageId: MessageIdWrapper? = null

    @Volatile
    private var activePlayback: PlaybackInstance? = null

    private var nextGeneration = 0L
    private val invalidatedGenerations = ConcurrentHashMap.newKeySet<Long>()
    private val playerMutex = Mutex()
    private var deletionObserverJob: Job? = null
    private var deletionObserverGeneration: Long? = null

    @Volatile
    private var foregroundPlayback: ForegroundPlayback? = null

    // shareIn replays the last paused message after its collector is gone. This publishes the
    // generation whose state is safe to show, so a stop hides that replay without uncovering it
    // for a playback that started afterwards.
    private val visiblePlaybackGeneration = MutableStateFlow<Long?>(null)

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

    // Flow contains the currently playing or paused voice message, or [PlayingAudioMessage.None]
    // when nothing is active. [visiblePlaybackGeneration] hides a stale paused replay after the
    // user leaves the conversation that owns it, including when a later playback is already current.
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
        .combine(visiblePlaybackGeneration) { playing, visibleGeneration ->
            val active = activePlayback
            if (
                visibleGeneration == null ||
                active == null ||
                active.generation != visibleGeneration ||
                playing !is PlayingAudioMessage.Some ||
                playing.messageId != active.message.messageId ||
                playing.conversationId != active.message.conversationId
            ) {
                PlayingAudioMessage.None
            } else {
                playing
            }
        }

    /**
     * True while a playing or paused voice message owns the foreground notification.
     * Process death clears this in-memory flag, so a restarted service must not post one.
     */
    fun hasActivePlayback(): Boolean = foregroundPlayback != null

    fun foregroundMessageId(): String? = foregroundPlayback?.messageId

    suspend fun playAudio(
        conversationId: ConversationId,
        messageId: String
    ) {
        playerMutex.withLock {
            playAudioLocked(conversationId, messageId)
        }
    }

    suspend fun setSpeed(speed: AudioSpeed) {
        playerMutex.withLock { applySpeed(speed) }
    }

    suspend fun forceToStopCurrentAudioMessage() {
        playerMutex.withLock {
            val current = activePlayback
            if (current == null) {
                servicesManager.value.stopPlayingAudioMessageService()
                audioFocusHelper.abandon()
                visiblePlaybackGeneration.value = null
                foregroundPlayback = null
            } else {
                invalidatedGenerations.add(current.generation)
                haltPlayback(current)
                releaseForeground(current)
            }
        }
    }

    /**
     * Stops the voice message of [conversationId], playing or paused, and drops the media
     * indicator. Playback that belongs to another conversation is left running.
     * Nothing happens when this conversation has no current voice message.
     *
     * The generation is invalidated before the mutex is taken, so a fetch or auto-play already
     * inside the mutex cannot start this instance, and the stop cannot clear a playback that
     * starts afterwards.
     */
    fun stopPlaybackForConversation(conversationId: ConversationId) {
        val target = activePlayback ?: return
        if (target.message.conversationId != conversationId) return
        invalidatedGenerations.add(target.generation)
        if (visiblePlaybackGeneration.value == target.generation) {
            visiblePlaybackGeneration.value = null
        }
        if (foregroundPlayback?.generation == target.generation) {
            foregroundPlayback = null
        }
        scope.launch {
            playerMutex.withLock {
                if (activePlayback != null && activePlayback?.generation != target.generation) return@withLock
                cancelDeletionObserver(target.generation)
                haltPlayback(target)
                releaseForeground(target)
            }
        }
    }

    private suspend fun playAudioLocked(conversationId: ConversationId, messageId: String) {
        val requested = MessageIdWrapper(conversationId, messageId)
        val current = activePlayback
        if (current != null && current.message == requested && current.generation !in invalidatedGenerations) {
            resumeOrPause(conversationId, messageId)
            visiblePlaybackGeneration.value = current.generation
            return
        }
        if (current != null) {
            invalidatedGenerations.add(current.generation)
            cancelDeletionObserver(current.generation)
            haltPlayback(current)
        }
        val instance = PlaybackInstance(requested, newGeneration())
        assignPlayback(instance)
        playAudioMessage(instance, previouslyResumedPosition(conversationId, messageId))
    }

    suspend fun resumeOrPauseCurrentAudioMessage() {
        playerMutex.withLock {
            currentAudioMessageId?.let { (conversationId, messageId) ->
                val current = activePlayback
                if (current != null && current.message == MessageIdWrapper(conversationId, messageId) && isCurrent(current)) {
                    resumeOrPause(conversationId, messageId)
                }
            }
        }
    }

    private suspend fun playAudioMessage(instance: PlaybackInstance, position: Int?) {
        val (conversationId, messageId) = instance.message
        if (!isCurrent(instance)) return

        val currentAccountResult = coreLogic.getGlobalScope().session.currentSession()
        if (currentAccountResult is CurrentSessionResult.Failure) {
            if (isCurrent(instance)) assignPlayback(null)
            return
        }
        val userId = (currentAccountResult as CurrentSessionResult.Success).accountInfo.userId

        observeAudioMessageDeletion(userId, instance)

        audioMessageStateUpdate.emit(
            AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(conversationId, messageId, AudioMediaPlayingState.Fetching)
        )
        if (!isCurrent(instance)) return
        // Publish only after Fetching is in the shared replay, so a stale paused value stays hidden.
        visiblePlaybackGeneration.value = instance.generation

        when (val result = getAssetMessage(userId, conversationId, messageId)) {
            is MessageAssetResult.Success -> {
                if (!isCurrent(instance)) return
                audioMessageStateUpdate.emit(
                    AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(
                        conversationId,
                        messageId,
                        AudioMediaPlayingState.SuccessfulFetching
                    )
                )

                if (isCurrent(instance)) {
                    try {
                        startPlayback(instance, result.decodedAssetPath.toString(), position)
                    } catch (e: IllegalStateException) {
                        onPlaybackStartFailed(instance, e)
                    } catch (e: IOException) {
                        onPlaybackStartFailed(instance, e)
                    }
                }
            }

            is MessageAssetResult.Failure -> {
                if (!isCurrent(instance)) return
                audioMessageStateUpdate.emit(
                    AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(
                        conversationId,
                        messageId,
                        AudioMediaPlayingState.Failed
                    )
                )
                if (isCurrent(instance)) assignPlayback(null)
                if (visiblePlaybackGeneration.value == instance.generation) visiblePlaybackGeneration.value = null
            }
        }
    }

    private suspend fun startPlayback(instance: PlaybackInstance, assetPath: String, position: Int?) {
        val (conversationId, messageId) = instance.message
        if (!isCurrent(instance)) return
        // the player may not be idle here (e.g. a previous stop was skipped while fetching, or another play request
        // for the same message finished first), and setDataSource throws unless the player is idle, so always reset first
        audioMediaPlayer.reset()
        audioMediaPlayer.setDataSource(context, Uri.parse(assetPath))
        audioMediaPlayer.prepare()
        if (!isCurrent(instance)) return

        if (position != null) audioMediaPlayer.seekTo(position)

        audioFocusHelper.request()
        audioMediaPlayer.start()

        applySpeed(_audioSpeed.value)
        if (!isCurrent(instance)) return

        audioMessageStateUpdate.emit(
            AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(conversationId, messageId, AudioMediaPlayingState.Playing)
        )
        if (!isCurrent(instance)) return

        foregroundPlayback = ForegroundPlayback(instance.generation, messageId)
        servicesManager.value.startPlayingAudioMessageService()

        audioMessageStateUpdate.emit(
            AudioMediaPlayerStateUpdate.TotalTimeUpdate(conversationId, messageId, audioMediaPlayer.duration)
        )
    }

    private suspend fun onPlaybackStartFailed(instance: PlaybackInstance, error: Exception) {
        appLogger.e("ConversationAudioMessagePlayer: failed to start playback: ${error.message}")
        if (!isCurrent(instance)) return
        audioMediaPlayer.reset()
        audioFocusHelper.abandon()
        audioMessageStateUpdate.emit(
            AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(
                instance.message.conversationId,
                instance.message.messageId,
                AudioMediaPlayingState.Failed
            )
        )
        if (isCurrent(instance)) assignPlayback(null)
        if (visiblePlaybackGeneration.value == instance.generation) visiblePlaybackGeneration.value = null
    }

    // stops the playback when the currently played message gets deleted, no matter if locally, remotely or by self-deletion
    private fun observeAudioMessageDeletion(userId: UserId, instance: PlaybackInstance) {
        deletionObserverJob?.cancel()
        deletionObserverJob = null
        deletionObserverGeneration = instance.generation
        val message = instance.message
        deletionObserverJob = scope.launch {
            coreLogic.getSessionScope(userId).messages.observeMessageById(message.conversationId, message.messageId)
                .firstOrNull { it.isDeleted() } ?: return@launch
            playerMutex.withLock {
                if (!isCurrent(instance)) return@withLock
                invalidatedGenerations.add(instance.generation)
                haltPlayback(instance)
                releaseForeground(instance)
            }
        }
    }

    private fun cancelDeletionObserver(generation: Long) {
        if (deletionObserverGeneration == generation) {
            deletionObserverJob?.cancel()
            deletionObserverJob = null
            deletionObserverGeneration = null
        }
    }

    private fun ObserveMessageByIdUseCase.Result.isDeleted(): Boolean = when (this) {
        is ObserveMessageByIdUseCase.Result.Success ->
            (message as? Message.Standalone)?.visibility.let { it != null && it != Message.Visibility.VISIBLE }
        is ObserveMessageByIdUseCase.Result.Failure -> cause == StorageFailure.DataNotFound
    }

    suspend fun setPosition(conversationId: ConversationId, messageId: String, position: Int) {
        playerMutex.withLock {
            val currentAudioState = audioMessageStateHistory[MessageIdWrapper(conversationId, messageId)]

            if (currentAudioState != null) {
                val isAudioMessageCurrentlyPlaying = currentAudioMessageId == MessageIdWrapper(conversationId, messageId)

                if (isAudioMessageCurrentlyPlaying) {
                    audioMediaPlayer.seekTo(position.toLong(), SEEK_CLOSEST_SYNC)
                }
            }

            seekToAudioPosition.emit(MessageIdWrapper(conversationId, messageId) to position)
        }
    }

    suspend fun preloadAudioMessage(conversationId: ConversationId, messageId: String) {
        val currentAccountResult = coreLogic.getGlobalScope().session.currentSession()
        if (currentAccountResult is CurrentSessionResult.Success) {
            val userId = currentAccountResult.accountInfo.userId
            getAssetMessage(userId, conversationId, messageId)
        }
    }

    private suspend fun resumeOrPause(conversationId: ConversationId, messageId: String) {
        if (audioMediaPlayer.isPlaying) {
            pause(conversationId, messageId)
            audioFocusHelper.abandon()
        } else {
            audioFocusHelper.request()
            resume(conversationId, messageId)
        }
    }

    private suspend fun pauseCurrentAudioMessage() {
        currentAudioMessageId?.let {
            val currentAudioState = audioMessageStateHistory[it]
            if (currentAudioState?.audioMediaPlayingState != AudioMediaPlayingState.Fetching) {
                pause(it.conversationId, it.messageId)
            }
        }
    }

    private suspend fun resumeCurrentAudioMessage() {
        currentAudioMessageId?.let {
            val currentAudioState = audioMessageStateHistory[it]
            if (currentAudioState?.audioMediaPlayingState != AudioMediaPlayingState.Fetching) {
                resume(it.conversationId, it.messageId)
            }
        }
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
        activePlayback?.let { foregroundPlayback = ForegroundPlayback(it.generation, messageId) }
        servicesManager.value.startPlayingAudioMessageService()
    }

    private suspend fun pause(conversationId: ConversationId, messageId: String) {
        audioMediaPlayer.pause()

        audioMessageStateUpdate.emit(
            AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(conversationId, messageId, AudioMediaPlayingState.Paused)
        )
    }

    /**
     * Resets the player for [target] only. A newer generation that already owns the player is left
     * running, including its id and foreground notification.
     */
    private suspend fun haltPlayback(target: PlaybackInstance) {
        if (activePlayback != null && activePlayback?.generation != target.generation) return
        val state = audioMessageStateHistory[target.message]
        if (state?.audioMediaPlayingState != AudioMediaPlayingState.Fetching) {
            audioMediaPlayer.reset()
            markMessageStopped(target.message.conversationId, target.message.messageId)
            audioMessageStateUpdate.emit(
                AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(
                    target.message.conversationId,
                    target.message.messageId,
                    AudioMediaPlayingState.Stopped,
                )
            )
            audioMessageStateUpdate.emit(
                AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(
                    target.message.conversationId,
                    target.message.messageId,
                    AudioMediaPlayingState.Completed,
                )
            )
            seekToAudioPosition.emit(target.message to 0)
        } else {
            markMessageStopped(target.message.conversationId, target.message.messageId)
            audioMessageStateUpdate.emit(
                AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(
                    target.message.conversationId,
                    target.message.messageId,
                    AudioMediaPlayingState.Stopped,
                )
            )
        }
        if (activePlayback == null || activePlayback?.generation == target.generation) {
            assignPlayback(null)
        }
        if (visiblePlaybackGeneration.value == target.generation) {
            visiblePlaybackGeneration.value = null
        }
    }

    private fun releaseForeground(target: PlaybackInstance) {
        val foreground = foregroundPlayback
        if (foreground != null && foreground.generation != target.generation) return
        foregroundPlayback = null
        servicesManager.value.stopPlayingAudioMessageService()
        audioFocusHelper.abandon()
    }

    private fun markMessageStopped(conversationId: ConversationId, messageId: String) {
        val key = MessageIdWrapper(conversationId, messageId)
        val current = audioMessageStateHistory.getOrDefault(key, AudioState.DEFAULT)
        audioMessageStateHistory = audioMessageStateHistory + (
            key to current.copy(
                audioMediaPlayingState = AudioMediaPlayingState.Completed,
                currentPositionInMs = 0,
            )
        )
    }

    private suspend fun applySpeed(speed: AudioSpeed) {
        val currentParams = audioMediaPlayer.playbackParams
        audioMediaPlayer.playbackParams = currentParams.setSpeed(speed.value)
        updateSpeedFlow()
    }

    private suspend fun updateSpeedFlow() {
        val currentSpeed = AudioSpeed.fromFloat(audioMediaPlayer.playbackParams.speed)
        _audioSpeed.emit(currentSpeed)
    }

    private suspend fun findNextAudioMessageId(finished: PlaybackInstance): String? {
        val currentAccountResult = coreLogic.getGlobalScope().session.currentSession()
        if (currentAccountResult !is CurrentSessionResult.Success) return null
        val nextAudio = coreLogic
            .getSessionScope(currentAccountResult.accountInfo.userId)
            .messages
            .getNextAudioMessageInConversation(finished.message.conversationId, finished.message.messageId)
        return (nextAudio as? GetNextAudioMessageInConversationUseCase.Result.Success)?.messageId
    }

    private fun newGeneration(): Long = ++nextGeneration

    private fun assignPlayback(instance: PlaybackInstance?) {
        activePlayback = instance
        currentAudioMessageId = instance?.message
    }

    private fun isCurrent(instance: PlaybackInstance): Boolean =
        activePlayback?.generation == instance.generation && instance.generation !in invalidatedGenerations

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
        activePlayback?.generation?.let { invalidatedGenerations.add(it) }
        deletionObserverJob?.cancel()
        deletionObserverJob = null
        deletionObserverGeneration = null
        audioMediaPlayer.reset()
        assignPlayback(null)
        audioMessageStateHistory = emptyMap()
        visiblePlaybackGeneration.value = null
        foregroundPlayback = null
        servicesManager.value.stopPlayingAudioMessageService()
    }

    private class PlaybackInstance(val message: MessageIdWrapper, val generation: Long)

    private class ForegroundPlayback(val generation: Long, val messageId: String)

    data class MessageIdWrapper(val conversationId: ConversationId, val messageId: String)
}

typealias GetAssetMessageKey = Triple<UserId, ConversationId, String>
