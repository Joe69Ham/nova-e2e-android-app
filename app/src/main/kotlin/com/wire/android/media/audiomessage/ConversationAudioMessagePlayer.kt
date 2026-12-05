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
import kotlinx.coroutines.delay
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
import java.util.concurrent.ConcurrentHashMap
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
        // SharedFlow.emit returns immediately when nobody collects. On an eager dispatcher the
        // completion callback would then start the next message before the leave that follows it.
        const val AUTOPLAY_TURN_MS = 1L
    }

    init {
        audioMediaPlayer.setOnCompletionListener {
            val ended = currentAudioMessageId
            if (ended != null) {
                val generation = playGeneration
                scope.launch { tryToPlayNextAudio(ended, generation) }
            }
        }
    }

    private var audioMessageStateHistory: Map<MessageIdWrapper, AudioState> = emptyMap()
    private var currentAudioMessageId: MessageIdWrapper? = null
    @Volatile private var playGeneration: Int = 0
    @Volatile private var focusGeneration: Int = -1
    private val chatEpoch = ConcurrentHashMap<ConversationId, Int>()
    private val playerLock = Any()
    private var directPlaybackState: AudioMediaPlayingState = AudioMediaPlayingState.Stopped
    private var deletionObserverJob: Job? = null

    /** Suspends inside [stop] while the current message is still the one being stopped. Tests only. */
    internal var suspendOnStateEmit: (suspend () -> Unit)? = null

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
            if (audioMessageStateUpdate.playGeneration >= 0 && audioMessageStateUpdate.playGeneration != playGeneration) {
                return@map audioMessageStateHistory
            }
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

    suspend fun playAudio(
        conversationId: ConversationId,
        messageId: String
    ) {
        playGeneration += 1
        val generation = playGeneration
        val epoch = epoch(conversationId)
        val isRequestedAudioMessageCurrentlyPlaying = currentAudioMessageId == MessageIdWrapper(conversationId, messageId)
        if (isRequestedAudioMessageCurrentlyPlaying) {
            resumeOrPause(conversationId, messageId)
        } else {
            stopCurrentAudioMessage()
            if (!dropOrder(conversationId, messageId, generation, epoch)) playAudioMessage(
                conversationId, messageId,
                previouslyResumedPosition(conversationId, messageId), generation, epoch
            )
        }
    }

    suspend fun setSpeed(speed: AudioSpeed) {
        val currentParams = audioMediaPlayer.playbackParams
        audioMediaPlayer.playbackParams = currentParams.setSpeed(speed.value)
        updateSpeedFlow()
    }

    suspend fun forceToStopCurrentAudioMessage() {
        stopCurrentAudioMessage()
        focusGeneration = -1
        servicesManager.value.stopPlayingAudioMessageService()
        audioFocusHelper.abandon()
    }

    suspend fun resumeOrPauseCurrentAudioMessage() {
        currentAudioMessageId?.let { (conversationId, messageId) ->
            resumeOrPause(conversationId, messageId)
        }
    }

    private suspend fun playAudioMessage(
        conversationId: ConversationId,
        messageId: String,
        position: Int?, generation: Int, epoch: Int
    ) {
        currentAudioMessageId = MessageIdWrapper(conversationId, messageId)

        val currentAccountResult = coreLogic.getGlobalScope().session.currentSession()
        val expired = dropOrder(conversationId, messageId, generation, epoch)
        val userId = (currentAccountResult as? CurrentSessionResult.Success)?.accountInfo?.userId
        if (expired || userId == null) return

        observeAudioMessageDeletion(userId, conversationId, messageId)

        markPlayback(conversationId, messageId, AudioMediaPlayingState.Fetching)
        audioMessageStateUpdate.emit(
            AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(conversationId, messageId, AudioMediaPlayingState.Fetching)
        )

        when (val result = getAssetMessage(userId, conversationId, messageId)) {
            is MessageAssetResult.Success -> {
                if (dropOrder(conversationId, messageId, generation, epoch)) return
                markPlayback(conversationId, messageId, AudioMediaPlayingState.SuccessfulFetching)
                audioMessageStateUpdate.emit(
                    AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(
                        conversationId,
                        messageId,
                        AudioMediaPlayingState.SuccessfulFetching
                    )
                )

                val isFetchedAudioCurrentlyQueuedToPlay = MessageIdWrapper(conversationId, messageId) == currentAudioMessageId

                if (isFetchedAudioCurrentlyQueuedToPlay) {
                    try {
                        startPlayback(conversationId, messageId, result.decodedAssetPath.toString(), position, generation, epoch)
                    } catch (e: IllegalStateException) {
                        onPlaybackStartFailed(conversationId, messageId, e, generation, epoch)
                    } catch (e: IOException) {
                        onPlaybackStartFailed(conversationId, messageId, e, generation, epoch)
                    }
                }
            }

            is MessageAssetResult.Failure -> if (!dropOrder(conversationId, messageId, generation, epoch)) {
                audioMessageStateUpdate.emit(
                    AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(
                        conversationId,
                        messageId,
                        AudioMediaPlayingState.Failed
                    )
                )
            }
        }
    }

    private suspend fun startPlayback(
        conversationId: ConversationId, messageId: String, assetPath: String,
        position: Int?, generation: Int, epoch: Int
    ) {
        if (dropOrder(conversationId, messageId, generation, epoch)) return
        // the player may not be idle here (e.g. a previous stop was skipped while fetching, or another play request
        // for the same message finished first), and setDataSource throws unless the player is idle, so always reset first
        audioMediaPlayer.reset()
        audioMediaPlayer.setDataSource(context, Uri.parse(assetPath))
        audioMediaPlayer.prepare()

        if (position != null) audioMediaPlayer.seekTo(position)

        requestFocus(generation)
        markPlayback(conversationId, messageId, AudioMediaPlayingState.Playing)
        audioMediaPlayer.start()

        setSpeed(_audioSpeed.value)
        if (!stillOwnsPlayback(conversationId, messageId, generation, epoch)) return

        audioMessageStateUpdate.emit(
            AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(conversationId, messageId, AudioMediaPlayingState.Playing)
        )
        if (!stillOwnsPlayback(conversationId, messageId, generation, epoch)) return
        servicesManager.value.startPlayingAudioMessageService()
        val totalTimeInMs = audioMediaPlayer.duration
        audioMessageStateUpdate.emit(
            AudioMediaPlayerStateUpdate.TotalTimeUpdate(conversationId, messageId, totalTimeInMs)
        )
    }

    private suspend fun onPlaybackStartFailed(
        conversationId: ConversationId, messageId: String, error: Exception, generation: Int, epoch: Int
    ) {
        if (!stillOwnsPlayback(conversationId, messageId, generation, epoch)) return
        appLogger.e("ConversationAudioMessagePlayer: failed to start playback: ${error.message}")
        synchronized(playerLock) {
            if (!stillOwnsPlayback(conversationId, messageId, generation, epoch)) return
            audioMediaPlayer.reset()
            focusGeneration = -1
        }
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
            if (currentAudioMessageId == MessageIdWrapper(conversationId, messageId)) {
                forceToStopCurrentAudioMessage()
                // when still fetching, stop is skipped, so clearing the id prevents the fetched audio from starting
                currentAudioMessageId = null
            }
        }
    }

    private fun ObserveMessageByIdUseCase.Result.isDeleted(): Boolean = when (this) {
        is ObserveMessageByIdUseCase.Result.Success ->
            (message as? Message.Standalone)?.visibility.let { it != null && it != Message.Visibility.VISIBLE }
        is ObserveMessageByIdUseCase.Result.Failure -> cause == StorageFailure.DataNotFound
    }

    suspend fun setPosition(conversationId: ConversationId, messageId: String, position: Int) {
        val currentAudioState = audioMessageStateHistory[MessageIdWrapper(conversationId, messageId)]

        if (currentAudioState != null) {
            val isAudioMessageCurrentlyPlaying = currentAudioMessageId == MessageIdWrapper(conversationId, messageId)

            if (isAudioMessageCurrentlyPlaying) {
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

    private suspend fun resumeOrPause(conversationId: ConversationId, messageId: String) {
        if (audioMediaPlayer.isPlaying) {
            pause(conversationId, messageId)
            focusGeneration = -1
            audioFocusHelper.abandon()
        } else {
            requestFocus(playGeneration)
            resume(conversationId, messageId)
        }
    }

    private suspend fun stopCurrentAudioMessage() {
        currentAudioMessageId?.let {
            val currentAudioState = audioMessageStateHistory[it]
            if (currentAudioState?.audioMediaPlayingState != AudioMediaPlayingState.Fetching) {
                stop(it.conversationId, it.messageId)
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
        markPlayback(conversationId, messageId, AudioMediaPlayingState.Playing)
        audioMediaPlayer.start()
        updateSpeedFlow()

        audioMessageStateUpdate.emit(
            AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(conversationId, messageId, AudioMediaPlayingState.Playing)
        )
        if (currentAudioMessageId == MessageIdWrapper(conversationId, messageId)) {
            servicesManager.value.startPlayingAudioMessageService()
        }
    }

    private suspend fun pause(conversationId: ConversationId, messageId: String) {
        audioMediaPlayer.pause()
        markPlayback(conversationId, messageId, AudioMediaPlayingState.Paused)

        audioMessageStateUpdate.emit(
            AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(conversationId, messageId, AudioMediaPlayingState.Paused)
        )
    }

    private suspend fun stop(conversationId: ConversationId, messageId: String) {
        suspendOnStateEmit?.invoke()
        val message = MessageIdWrapper(conversationId, messageId)
        if (currentAudioMessageId != message) return
        synchronized(playerLock) {
            if (currentAudioMessageId != message) return
            // A delayed focus callback must not pause or start the player after this reset.
            focusGeneration = -1
            audioMediaPlayer.reset()
        }

        audioMessageStateUpdate.emit(
            AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(conversationId, messageId, AudioMediaPlayingState.Stopped)
        )

        audioMessageStateUpdate.emit(
            AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(conversationId, messageId, AudioMediaPlayingState.Completed)
        )

        seekToAudioPosition.emit(message to 0)
        if (currentAudioMessageId == message) {
            currentAudioMessageId = null
            directPlaybackState = AudioMediaPlayingState.Stopped
        }
    }

    private suspend fun updateSpeedFlow() {
        val currentSpeed = AudioSpeed.fromFloat(audioMediaPlayer.playbackParams.speed)
        _audioSpeed.emit(currentSpeed)
    }

    private suspend fun tryToPlayNextAudio(ended: MessageIdWrapper, generation: Int) {
        val (conversationId, currentMessageId) = ended
        val epoch = epoch(conversationId)
        val currentAccountResult = coreLogic.getGlobalScope().session.currentSession()
        val nextMessageId = if (currentAccountResult is CurrentSessionResult.Success) {
            val nextAudio = coreLogic
                .getSessionScope(currentAccountResult.accountInfo.userId)
                .messages
                .getNextAudioMessageInConversation(conversationId, currentMessageId)
            (nextAudio as? GetNextAudioMessageInConversationUseCase.Result.Success)?.messageId
        } else {
            null
        }
        if (audioMessageStateUpdate.subscriptionCount.value == 0) delay(AUTOPLAY_TURN_MS)
        withContext(dispatchers.main()) {
            if (currentAudioMessageId != ended || playGeneration != generation || epoch(conversationId) != epoch) {
                return@withContext
            }
            if (nextMessageId != null) playAudio(conversationId, nextMessageId) else forceToStopCurrentAudioMessage()
        }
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
        deletionObserverJob?.cancel()
        synchronized(playerLock) {
            audioMediaPlayer.reset()
            currentAudioMessageId = null
            directPlaybackState = AudioMediaPlayingState.Stopped
            focusGeneration = -1
        }
        audioMessageStateHistory = emptyMap()
        servicesManager.value.stopPlayingAudioMessageService()
    }

    internal fun currentPlayingOrPausedMessage(): MessageIdWrapper? {
        val current = currentAudioMessageId ?: return null
        val playing = directPlaybackState == AudioMediaPlayingState.Playing || directPlaybackState == AudioMediaPlayingState.Paused
        return if (playing) current else null
    }

    internal fun leavePlayback(conversationId: ConversationId): LeavePlayback? {
        val current = currentAudioMessageId ?: return null
        if (current.conversationId != conversationId || !directPlaybackState.activeForLeave()) return null
        return LeavePlayback(current.conversationId, current.messageId, playGeneration)
    }

    internal fun cancelOrderedPlayback(conversationId: ConversationId) {
        invalidate(conversationId)
    }

    internal fun stopLeaving(playback: LeavePlayback): Boolean {
        synchronized(playerLock) {
            val current = currentAudioMessageId
            if (current == null ||
                current != MessageIdWrapper(playback.conversationId, playback.messageId) ||
                playGeneration != playback.generation ||
                !directPlaybackState.activeForLeave()
            ) return false
            val fetching = directPlaybackState == AudioMediaPlayingState.Fetching
            currentAudioMessageId = null
            directPlaybackState = AudioMediaPlayingState.Stopped
            focusGeneration = -1
            if (!fetching) audioMediaPlayer.reset()
        }
        invalidate(playback.conversationId)
        servicesManager.value.stopPlayingAudioMessageService()
        audioFocusHelper.abandon()
        deletionObserverJob?.cancel()
        deletionObserverJob = null
        return true
    }

    internal suspend fun emitLeaveStopped(playback: LeavePlayback) {
        val (conversationId, messageId, generation) = playback
        suspend fun playing(state: AudioMediaPlayingState) = audioMessageStateUpdate.emit(
            AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(conversationId, messageId, state, generation)
        )
        playing(AudioMediaPlayingState.Stopped)
        playing(AudioMediaPlayingState.Completed)
        audioMessageStateUpdate.emit(AudioMediaPlayerStateUpdate.PositionChangeUpdate(conversationId, messageId, 0, generation))
    }

    internal fun stopIfChatFinishes(conversationId: ConversationId) {
        cancelOrderedPlayback(conversationId)
        val playback = leavePlayback(conversationId) ?: return
        if (stopLeaving(playback)) scope.launch { emitLeaveStopped(playback) }
    }

    internal fun stopBecauseTaskRemoved() {
        currentAudioMessageId?.let { stopIfChatFinishes(it.conversationId) }
    }

    private fun stillOwnsPlayback(conversationId: ConversationId, messageId: String, generation: Int, epoch: Int) =
        playGeneration == generation && epoch(conversationId) == epoch &&
            currentAudioMessageId == MessageIdWrapper(conversationId, messageId)

    private fun dropOrder(conversationId: ConversationId, messageId: String, generation: Int, epoch: Int): Boolean {
        if (playGeneration == generation && epoch(conversationId) == epoch) return false
        if (currentAudioMessageId != MessageIdWrapper(conversationId, messageId) || playGeneration != generation) return true
        synchronized(playerLock) {
            currentAudioMessageId = null
            directPlaybackState = AudioMediaPlayingState.Stopped
            focusGeneration = -1
        }
        servicesManager.value.stopPlayingAudioMessageService()
        audioFocusHelper.abandon()
        return true
    }

    private fun epoch(conversationId: ConversationId): Int = chatEpoch[conversationId] ?: 0

    private fun invalidate(conversationId: ConversationId) {
        chatEpoch.compute(conversationId) { _, current -> (current ?: 0) + 1 }
    }

    private fun requestFocus(generation: Int): Boolean {
        focusGeneration = generation
        audioFocusHelper.setListener(
            onPauseCurrentAudio = { scope.launch { applyFocus(generation, pauseFocus = true) } },
            onResumeCurrentAudio = { scope.launch { applyFocus(generation, pauseFocus = false) } },
        )
        return audioFocusHelper.request()
    }

    private suspend fun applyFocus(generation: Int, pauseFocus: Boolean) {
        val message = synchronized(playerLock) {
            val current = currentAudioMessageId
            val samePlayback = current != null && generation == playGeneration && generation == focusGeneration
            val stateMatches = if (pauseFocus) {
                directPlaybackState == AudioMediaPlayingState.Playing
            } else {
                directPlaybackState == AudioMediaPlayingState.Paused
            }
            if (current == null || !samePlayback || !stateMatches) {
                null
            } else {
                if (pauseFocus) audioMediaPlayer.pause() else audioMediaPlayer.start()
                current
            }
        } ?: return
        val (conversationId, messageId) = message
        val state = if (pauseFocus) AudioMediaPlayingState.Paused else AudioMediaPlayingState.Playing
        markPlayback(conversationId, messageId, state)
        if (!pauseFocus) updateSpeedFlow()
        audioMessageStateUpdate.emit(
            AudioMediaPlayerStateUpdate.AudioMediaPlayingStateUpdate(conversationId, messageId, state)
        )
        if (!pauseFocus && currentAudioMessageId == message) servicesManager.value.startPlayingAudioMessageService()
    }

    internal suspend fun stopIfStill(playback: LeavePlayback) = withContext(dispatchers.main()) {
        if (stopLeaving(playback)) emitLeaveStopped(playback)
    }

    private fun markPlayback(conversationId: ConversationId, messageId: String, state: AudioMediaPlayingState) {
        if (currentAudioMessageId == MessageIdWrapper(conversationId, messageId)) directPlaybackState = state
    }

    private fun AudioMediaPlayingState.activeForLeave(): Boolean =
        this == AudioMediaPlayingState.Playing || this == AudioMediaPlayingState.Paused ||
            this == AudioMediaPlayingState.Fetching || this == AudioMediaPlayingState.SuccessfulFetching

    internal data class LeavePlayback(val conversationId: ConversationId, val messageId: String, val generation: Int)

    data class MessageIdWrapper(val conversationId: ConversationId, val messageId: String)
}

typealias GetAssetMessageKey = Triple<UserId, ConversationId, String>
