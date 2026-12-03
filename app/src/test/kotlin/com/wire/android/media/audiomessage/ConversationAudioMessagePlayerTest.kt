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
package com.wire.android.media.audiomessage

import android.content.Context
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.Uri
import app.cash.turbine.TurbineTestContext
import app.cash.turbine.test
import com.wire.android.config.TestDispatcherProvider
import com.wire.android.framework.TestMessage
import com.wire.android.media.audiomessage.ConversationAudioMessagePlayer.MessageIdWrapper
import com.wire.android.services.ServicesManager
import com.wire.kalium.common.error.NetworkFailure
import com.wire.kalium.common.error.StorageFailure
import com.wire.kalium.logic.CoreLogic
import com.wire.kalium.logic.data.auth.AccountInfo
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.message.Message
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.asset.GetMessageAssetUseCase
import com.wire.kalium.logic.feature.asset.MessageAssetResult
import com.wire.kalium.logic.feature.message.GetMessageByIdUseCase
import com.wire.kalium.logic.feature.message.GetNextAudioMessageInConversationUseCase
import com.wire.kalium.logic.feature.message.GetSenderNameByMessageIdUseCase
import com.wire.kalium.logic.feature.message.ObserveMessageByIdUseCase
import com.wire.kalium.logic.feature.session.CurrentSessionResult
import io.mockk.MockKAnnotations
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.impl.annotations.MockK
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.mockk.eq
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toOkioPath
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

private val dispatcher = UnconfinedTestDispatcher()
private val CONVERSATION_ID = ConversationId("some-dummy-value", "some.dummy.domain")
private const val AUDIO_MESSAGE_ID = "some-dummy-message-id"

@Suppress("LongMethod")
class ConversationAudioMessagePlayerTest {

    @TempDir
    lateinit var tempDir: File

    @Test
    fun givenTheSuccessfulAssetFetch_whenPlayingAudioForFirstTime_thenEmitStatesAsExpected() = runTest(dispatcher) {
        val testAudioMessageId = "some-dummy-message-id"
        val conversationId = ConversationId("some-dummy-value", "some.dummy.domain")
        val messageIdWrapper = MessageIdWrapper(conversationId, testAudioMessageId)
        val (arrangement, conversationAudioMessagePlayer) = Arrangement(tempDir)
            .withAudioMediaPlayerReturningTotalTime(1000)
            .withSuccessfulAssetFetch()
            .withCurrentSession()
            .arrange()

        conversationAudioMessagePlayer.observableAudioMessagesState.test {
            // skip first emit from onStart
            awaitItem()
            conversationAudioMessagePlayer.playAudio(
                conversationId,
                testAudioMessageId
            )

            awaitAndAssertStateUpdate { state ->
                val currentState = state[messageIdWrapper]
                assert(currentState != null)
                assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.Fetching)
            }
            awaitAndAssertStateUpdate { state ->
                val currentState = state[messageIdWrapper]
                assert(currentState != null)
                assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.SuccessfulFetching)
            }
            awaitAndAssertStateUpdate { state ->
                val currentState = state[messageIdWrapper]
                assert(currentState != null)
                assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.Playing)
            }
            awaitAndAssertStateUpdate { state ->
                val currentState = state[messageIdWrapper]
                assert(currentState != null)

                val totalTime = currentState!!.totalTimeInMs
                assert(totalTime is AudioState.TotalTimeInMs.Known)
                assert((totalTime as AudioState.TotalTimeInMs.Known).value == 1000)
            }

            cancelAndIgnoreRemainingEvents()
        }

        with(arrangement) {
            verify { mediaPlayer.prepare() }
            verify { mediaPlayer.setDataSource(any(), any()) }
            verify { mediaPlayer.start() }

            verify(exactly = 1) { audioFocusHelper.request() }
            verify(exactly = 1) { servicesManager.startPlayingAudioMessageService() }

            verify(exactly = 0) { mediaPlayer.seekTo(any()) }
        }
    }

    @Test
    fun givenTheSuccessfulAssetFetch_whenPlayingTheSameMessageIdTwiceSequentially_thenEmitStatesAsExpected() = runTest(dispatcher) {
        val testAudioMessageId = "some-dummy-message-id"
        val conversationId = ConversationId("some-dummy-value", "some.dummy.domain")
        val messageIdWrapper = MessageIdWrapper(conversationId, testAudioMessageId)
        val (arrangement, conversationAudioMessagePlayer) = Arrangement(tempDir)
            .withSuccessfulAssetFetch()
            .withCurrentSession()
            .withAudioMediaPlayerReturningTotalTime(1000)
            .withMediaPlayerPlaying()
            .arrange()

        conversationAudioMessagePlayer.observableAudioMessagesState.test {
            // skip first emit from onStart
            awaitItem()
            // playing first time
            conversationAudioMessagePlayer.playAudio(
                conversationId,
                testAudioMessageId
            )

            awaitAndAssertStateUpdate { state ->
                val currentState = state[messageIdWrapper]
                assert(currentState != null)
                assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.Fetching)
            }
            awaitAndAssertStateUpdate { state ->
                val currentState = state[messageIdWrapper]
                assert(currentState != null)
                assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.SuccessfulFetching)
            }
            awaitAndAssertStateUpdate { state ->
                val currentState = state[messageIdWrapper]
                assert(currentState != null)
                assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.Playing)
            }
            awaitItem() // currentPosition update
            awaitAndAssertStateUpdate { state ->
                val currentState = state[messageIdWrapper]
                assert(currentState != null)

                val totalTime = currentState!!.totalTimeInMs
                assert(totalTime is AudioState.TotalTimeInMs.Known)
                assert((totalTime as AudioState.TotalTimeInMs.Known).value == 1000)
            }

            // playing second time
            conversationAudioMessagePlayer.playAudio(
                conversationId,
                testAudioMessageId
            )
            awaitAndAssertStateUpdate { state ->
                val currentState = state[messageIdWrapper]
                assert(currentState != null)
                assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.Paused)
            }

            cancelAndIgnoreRemainingEvents()
        }

        with(arrangement) {
            verify(exactly = 1) { mediaPlayer.prepare() }
            verify(exactly = 1) { mediaPlayer.setDataSource(any(), any()) }
            verify(exactly = 1) { mediaPlayer.start() }
            verify(exactly = 1) { mediaPlayer.pause() }

            verify(exactly = 0) { mediaPlayer.seekTo(any()) }
        }
    }

    @Test
    fun givenTheSuccessfulAssetFetch_whenPlayingDifferentAudioAfterFirstOneIsPlayed_thenEmitStatesAsExpected() =
        runTest(dispatcher) {
            val firstAudioMessageId = "some-dummy-message-id1"
            val secondAudioMessageId = "some-dummy-message-id2"
            val conversationId = ConversationId("some-dummy-value", "some.dummy.domain")
            val firstAudioMessageIdWrapper = MessageIdWrapper(conversationId, firstAudioMessageId)
            val secondAudioMessageIdWrapper = MessageIdWrapper(conversationId, secondAudioMessageId)
            val (arrangement, conversationAudioMessagePlayer) = Arrangement(tempDir)
                .withSuccessfulAssetFetch()
                .withCurrentSession()
                .withAudioMediaPlayerReturningTotalTime(1000)
                .arrange()

            conversationAudioMessagePlayer.observableAudioMessagesState.test {
                // skip first emit from onStart
                awaitItem()
                // playing first audio message
                conversationAudioMessagePlayer.playAudio(
                    conversationId,
                    firstAudioMessageId
                )

                awaitAndAssertStateUpdate { state ->
                    val currentState = state[firstAudioMessageIdWrapper]
                    assert(currentState != null)
                    assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.Fetching)
                }
                awaitAndAssertStateUpdate { state ->
                    val currentState = state[firstAudioMessageIdWrapper]
                    assert(currentState != null)
                    assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.SuccessfulFetching)
                }
                awaitAndAssertStateUpdate { state ->
                    val currentState = state[firstAudioMessageIdWrapper]
                    assert(currentState != null)
                    assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.Playing)
                }
                awaitAndAssertStateUpdate { state ->
                    val currentState = state[firstAudioMessageIdWrapper]
                    assert(currentState != null)
                    val totalTime = currentState!!.totalTimeInMs
                    assert(totalTime is AudioState.TotalTimeInMs.Known)
                    assert((totalTime as AudioState.TotalTimeInMs.Known).value == 1000)
                }

                // playing second audio message
                conversationAudioMessagePlayer.playAudio(
                    conversationId,
                    secondAudioMessageId
                )
                awaitAndAssertStateUpdate { state ->
                    val currentState = state[firstAudioMessageIdWrapper]
                    assert(currentState != null)
                    assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.Stopped)
                }
                awaitAndAssertStateUpdate { state ->
                    val currentState = state[firstAudioMessageIdWrapper]
                    assert(currentState != null)
                    assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.Completed)
                }
                awaitItem() // seekToAudioPosition
                awaitAndAssertStateUpdate { state ->
                    assertEquals(2, state.size)

                    val currentState = state[secondAudioMessageIdWrapper]
                    assert(currentState != null)
                    assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.Fetching)
                }
                awaitAndAssertStateUpdate { state ->
                    val currentState = state[secondAudioMessageIdWrapper]
                    assert(currentState != null)
                    assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.SuccessfulFetching)
                }
                awaitAndAssertStateUpdate { state ->
                    val currentState = state[secondAudioMessageIdWrapper]
                    assert(currentState != null)
                    assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.Playing)
                }

                cancelAndIgnoreRemainingEvents()
            }

            with(arrangement) {
                verify(exactly = 2) { mediaPlayer.prepare() }
                verify(exactly = 2) { mediaPlayer.setDataSource(any(), any()) }
                verify(exactly = 2) { mediaPlayer.start() }

                verify(exactly = 0) { mediaPlayer.seekTo(any()) }
            }
        }

    @Test
    fun givenTheSuccessfulAssetFetch_whenPlayingDifferentAudioAfterFirstOneIsPlayedAndSecondResumed_thenEmitStatesAsExpected() =
        runTest(dispatcher) {
            val firstAudioMessageId = "some-dummy-message-id1"
            val secondAudioMessageId = "some-dummy-message-id2"
            val conversationId = ConversationId("some-dummy-value", "some.dummy.domain")
            val firstAudioMessageIdWrapper = MessageIdWrapper(conversationId, firstAudioMessageId)
            val secondAudioMessageIdWrapper = MessageIdWrapper(conversationId, secondAudioMessageId)
            val (arrangement, conversationAudioMessagePlayer) = Arrangement(tempDir)
                .withSuccessfulAssetFetch()
                .withCurrentSession()
                .withAudioMediaPlayerReturningTotalTime(1000)
                .arrange()

            conversationAudioMessagePlayer.observableAudioMessagesState.test {
                // skip first emit from onStart
                awaitItem()
                // playing first audio message
                conversationAudioMessagePlayer.playAudio(
                    conversationId,
                    firstAudioMessageId
                )

                awaitAndAssertStateUpdate { state ->
                    val currentState = state[firstAudioMessageIdWrapper]
                    assert(currentState != null)
                    assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.Fetching)
                }
                awaitAndAssertStateUpdate { state ->
                    val currentState = state[firstAudioMessageIdWrapper]
                    assert(currentState != null)
                    assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.SuccessfulFetching)
                }
                awaitAndAssertStateUpdate { state ->
                    val currentState = state[firstAudioMessageIdWrapper]
                    assert(currentState != null)
                    assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.Playing)
                }
                awaitAndAssertStateUpdate { state ->
                    val currentState = state[firstAudioMessageIdWrapper]
                    assert(currentState != null)

                    val totalTime = currentState!!.totalTimeInMs
                    assert(totalTime is AudioState.TotalTimeInMs.Known)
                    assert((totalTime as AudioState.TotalTimeInMs.Known).value == 1000)
                }

                // playing second audio message
                conversationAudioMessagePlayer.playAudio(
                    ConversationId("some-dummy-value", "some.dummy.domain"),
                    secondAudioMessageId
                )

                awaitAndAssertStateUpdate { state ->
                    val currentState = state[firstAudioMessageIdWrapper]
                    assert(currentState != null)
                    assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.Stopped)
                }
                awaitAndAssertStateUpdate { state ->
                    val currentState = state[firstAudioMessageIdWrapper]
                    assert(currentState != null)
                    assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.Completed)
                }
                awaitItem() // seekToAudioPosition
                awaitAndAssertStateUpdate { state ->
                    assertEquals(2, state.size)

                    val currentState = state[secondAudioMessageIdWrapper]
                    assert(currentState != null)
                    assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.Fetching)
                }
                awaitAndAssertStateUpdate { state ->
                    val currentState = state[secondAudioMessageIdWrapper]
                    assert(currentState != null)
                    assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.SuccessfulFetching)
                }
                awaitAndAssertStateUpdate { state ->
                    val currentState = state[secondAudioMessageIdWrapper]
                    assert(currentState != null)
                    assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.Playing)
                }

                awaitAndAssertStateUpdate { state ->
                    val currentState = state[firstAudioMessageIdWrapper]
                    assert(currentState != null)
                    val totalTime = currentState!!.totalTimeInMs
                    assert(totalTime is AudioState.TotalTimeInMs.Known)
                    assert((totalTime as AudioState.TotalTimeInMs.Known).value == 1000)
                }

                // playing first audio message again, resuming it
                conversationAudioMessagePlayer.playAudio(
                    ConversationId("some-dummy-value", "some.dummy.domain"),
                    firstAudioMessageId
                )
                awaitAndAssertStateUpdate { state ->
                    val currentState = state[secondAudioMessageIdWrapper]
                    assert(currentState != null)
                    assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.Stopped)
                }
                awaitAndAssertStateUpdate { state ->
                    val currentState = state[firstAudioMessageIdWrapper]
                    assert(currentState != null)
                    assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.Completed)
                }
                awaitItem() // seekToAudioPosition
                awaitAndAssertStateUpdate { state ->
                    val currentState = state[firstAudioMessageIdWrapper]
                    assert(currentState != null)
                    assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.Fetching)
                }
                awaitAndAssertStateUpdate { state ->
                    val currentState = state[firstAudioMessageIdWrapper]
                    assert(currentState != null)
                    assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.SuccessfulFetching)
                }
                awaitAndAssertStateUpdate { state ->
                    val currentState = state[firstAudioMessageIdWrapper]
                    assert(currentState != null)
                    assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.Playing)
                }
                awaitAndAssertStateUpdate { state ->
                    val currentState = state[firstAudioMessageIdWrapper]
                    assert(currentState != null)

                    val totalTime = currentState!!.totalTimeInMs
                    assert(totalTime is AudioState.TotalTimeInMs.Known)
                    assert((totalTime as AudioState.TotalTimeInMs.Known).value == 1000)
                }
                cancelAndIgnoreRemainingEvents()
            }

            with(arrangement) {
                verify(exactly = 3) { mediaPlayer.prepare() }
                verify(exactly = 3) { mediaPlayer.setDataSource(any(), any()) }
                verify(exactly = 3) { mediaPlayer.start() }

                verify(exactly = 1) { mediaPlayer.seekTo(any()) }
            }
        }

    @Test
    fun givenTheSuccessfulAssetFetch_whenPlayingDifferentAudioAfterFirstOneIsPlayedAndSecondStoppedAndResume_thenEmitStatesAsExpected() =
        runTest(dispatcher) {
            val testAudioMessageId = "some-dummy-message-id"
            val conversationId = ConversationId("some-dummy-value", "some.dummy.domain")
            val messageIdWrapper = MessageIdWrapper(conversationId, testAudioMessageId)
            val (arrangement, conversationAudioMessagePlayer) = Arrangement(tempDir)
                .withSuccessfulAssetFetch()
                .withCurrentSession()
                .withAudioMediaPlayerReturningTotalTime(1000)
                .withMediaPlayerPlaying()
                .arrange()

            conversationAudioMessagePlayer.observableAudioMessagesState.test {
                // skip first emit from onStart
                awaitItem()
                // playing first time
                conversationAudioMessagePlayer.playAudio(
                    conversationId,
                    testAudioMessageId
                )

                awaitAndAssertStateUpdate { state ->
                    val currentState = state[messageIdWrapper]
                    assert(currentState != null)
                    assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.Fetching)
                }
                awaitAndAssertStateUpdate { state ->
                    val currentState = state[messageIdWrapper]
                    assert(currentState != null)
                    assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.SuccessfulFetching)
                }
                awaitAndAssertStateUpdate { state ->
                    val currentState = state[messageIdWrapper]
                    assert(currentState != null)
                    assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.Playing)
                }
                awaitItem() // currentPosition update
                awaitAndAssertStateUpdate { state ->
                    val currentState = state[messageIdWrapper]
                    assert(currentState != null)
                    val totalTime = currentState!!.totalTimeInMs
                    assert(totalTime is AudioState.TotalTimeInMs.Known)
                    assert((totalTime as AudioState.TotalTimeInMs.Known).value == 1000)
                }

                // playing second time
                conversationAudioMessagePlayer.playAudio(
                    conversationId,
                    testAudioMessageId
                )
                awaitAndAssertStateUpdate { state ->
                    val currentState = state[messageIdWrapper]
                    assert(currentState != null)
                    assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.Paused)
                }

                // stop the media player by mocking the return value of isPlaying
                arrangement.withMediaPlayerStopped()

                // playing third time
                conversationAudioMessagePlayer.playAudio(
                    conversationId,
                    testAudioMessageId
                )
                awaitAndAssertStateUpdate { state ->
                    val currentState = state[messageIdWrapper]
                    assert(currentState != null)
                    assert(currentState!!.audioMediaPlayingState is AudioMediaPlayingState.Playing)
                }

                cancelAndIgnoreRemainingEvents()
            }

            with(arrangement) {
                verify(exactly = 1) { mediaPlayer.prepare() }
                verify(exactly = 1) { mediaPlayer.setDataSource(any(), any()) }
                verify(exactly = 2) { mediaPlayer.start() }
                verify(exactly = 1) { mediaPlayer.pause() }

                verify(exactly = 0) { mediaPlayer.seekTo(any()) }
            }
        }

    @Test
    fun givenTheSuccessfulAssetFetch_whenAudioSpeedChanged_thenMediaPlayerParamsWereUpdated() = runTest(dispatcher) {
        val params = PlaybackParams()
        val (arrangement, conversationAudioMessagePlayer) = Arrangement(tempDir)
            .withSuccessfulAssetFetch()
            .withCurrentSession()
            .withAudioMediaPlayerReturningParams(params)
            .arrange()

        // when
        conversationAudioMessagePlayer.setSpeed(AudioSpeed.MAX)

        // then
        verify(exactly = 1) { arrangement.mediaPlayer.playbackParams = params.setSpeed(2F) }
    }

    @Test
    fun givenPlayingAudioMessage_whenStopAudioCalled_thenServiceStoppedAndAudioFocusAbandoned() = runTest(dispatcher) {
        val testAudioMessageId = "some-dummy-message-id"
        val conversationId = ConversationId("some-dummy-value", "some.dummy.domain")
        val (arrangement, conversationAudioMessagePlayer) = Arrangement(tempDir)
            .withAudioMediaPlayerReturningTotalTime(1000)
            .withSuccessfulAssetFetch()
            .withCurrentSession()
            .arrange()

        conversationAudioMessagePlayer.observableAudioMessagesState.test {
            // skip first emit from onStart
            awaitItem()
            conversationAudioMessagePlayer.playAudio(
                conversationId,
                testAudioMessageId
            )

            conversationAudioMessagePlayer.forceToStopCurrentAudioMessage()

            cancelAndIgnoreRemainingEvents()
        }

        with(arrangement) {
            verify(exactly = 1) { audioFocusHelper.abandon() }
            verify(exactly = 1) { servicesManager.stopPlayingAudioMessageService() }
        }
    }

    @Test
    fun givenCachedSuccessfulAudioMessageFetchWithExistingFile_whenPlayingAgain_thenReuseTheSameAssetResult() = runTest(dispatcher) {
        val audioMessageId = "some-dummy-message-id"
        val conversationId = ConversationId("some-dummy-value", "some.dummy.domain")
        val (arrangement, conversationAudioMessagePlayer) = Arrangement(tempDir)
            .withAudioMediaPlayerReturningTotalTime(1000)
            .withSuccessfulAssetFetch(fileExists = true)
            .withCurrentSession()
            .arrange()

        conversationAudioMessagePlayer.playAudio(conversationId, audioMessageId) // play the first time
        conversationAudioMessagePlayer.forceToStopCurrentAudioMessage() // mock the completion of the audio media player
        conversationAudioMessagePlayer.playAudio(conversationId, audioMessageId) // play the second time

        with(arrangement) {
            coVerify(exactly = 1) { // only one time because the result is cached
                getAssetMessage(conversationId, audioMessageId)
            }
        }
    }

    @Test
    fun givenCachedSuccessfulAudioMessageFetchWithNonExistingFile_whenPlayingAgain_thenGetAssetAgain() = runTest(dispatcher) {
        val audioMessageId = "some-dummy-message-id"
        val conversationId = ConversationId("some-dummy-value", "some.dummy.domain")
        val (arrangement, conversationAudioMessagePlayer) = Arrangement(tempDir)
            .withAudioMediaPlayerReturningTotalTime(1000)
            .withSuccessfulAssetFetch()
            .withCurrentSession()
            .arrange()

        arrangement.withSuccessfulAssetFetch(fileExists = true) // first time the file exists
        conversationAudioMessagePlayer.playAudio(conversationId, audioMessageId) // play the first time
        conversationAudioMessagePlayer.forceToStopCurrentAudioMessage() // mock the completion of the audio media player
        arrangement.withSuccessfulAssetFetch(fileExists = false) // second time the file does not exist anymore
        conversationAudioMessagePlayer.playAudio(conversationId, audioMessageId) // play the second time

        with(arrangement) {
            coVerify(exactly = 2) { // two times because the file did not exist so it's fetched again with proper file path
                getAssetMessage(conversationId, audioMessageId)
            }
        }
    }

    @Test
    fun givenCachedFailedAudioMessageFetch_whenPlayingAgain_thenGetAssetAgain() = runTest(dispatcher) {
        val audioMessageId = "some-dummy-message-id"
        val conversationId = ConversationId("some-dummy-value", "some.dummy.domain")
        val (arrangement, conversationAudioMessagePlayer) = Arrangement(tempDir)
            .withAudioMediaPlayerReturningTotalTime(1000)
            .withFailedAssetFetch()
            .withCurrentSession()
            .arrange()

        conversationAudioMessagePlayer.playAudio(conversationId, audioMessageId) // play the first time
        conversationAudioMessagePlayer.forceToStopCurrentAudioMessage() // mock the completion of the audio media player
        conversationAudioMessagePlayer.playAudio(conversationId, audioMessageId) // play the second time

        with(arrangement) {
            coVerify(exactly = 2) { // two times because the result is failed so it's fetched again
                getAssetMessage(conversationId, audioMessageId)
            }
        }
    }

    @Test
    fun givenPlayingAudioMessage_whenMessageIsDeletedForEveryone_thenStopPlayback() = runTest(dispatcher) {
        val audioMessageId = "some-dummy-message-id"
        val conversationId = ConversationId("some-dummy-value", "some.dummy.domain")
        val (arrangement, conversationAudioMessagePlayer) = Arrangement(tempDir)
            .withAudioMediaPlayerReturningTotalTime(1000)
            .withSuccessfulAssetFetch()
            .withCurrentSession()
            .arrange()

        conversationAudioMessagePlayer.playAudio(conversationId, audioMessageId)
        arrangement.withMessageDeletedForEveryone(audioMessageId)

        with(arrangement) {
            verify(exactly = 2) { mediaPlayer.reset() } // once before playing, once when stopping
            verify(exactly = 1) { servicesManager.stopPlayingAudioMessageService() }
            verify(exactly = 1) { audioFocusHelper.abandon() }
        }
    }

    @Test
    fun givenPlayingAudioMessage_whenMessageIsRemoved_thenStopPlayback() = runTest(dispatcher) {
        val audioMessageId = "some-dummy-message-id"
        val conversationId = ConversationId("some-dummy-value", "some.dummy.domain")
        val (arrangement, conversationAudioMessagePlayer) = Arrangement(tempDir)
            .withAudioMediaPlayerReturningTotalTime(1000)
            .withSuccessfulAssetFetch()
            .withCurrentSession()
            .arrange()

        conversationAudioMessagePlayer.playAudio(conversationId, audioMessageId)
        arrangement.withMessageObserveResult(audioMessageId, ObserveMessageByIdUseCase.Result.Failure(StorageFailure.DataNotFound))

        with(arrangement) {
            verify(exactly = 2) { mediaPlayer.reset() } // once before playing, once when stopping
            verify(exactly = 1) { servicesManager.stopPlayingAudioMessageService() }
        }
    }

    @Test
    fun givenPlayingAudioMessage_whenObservingMessageFailsWithGenericError_thenKeepPlaying() = runTest(dispatcher) {
        val audioMessageId = "some-dummy-message-id"
        val conversationId = ConversationId("some-dummy-value", "some.dummy.domain")
        val (arrangement, conversationAudioMessagePlayer) = Arrangement(tempDir)
            .withAudioMediaPlayerReturningTotalTime(1000)
            .withSuccessfulAssetFetch()
            .withCurrentSession()
            .arrange()

        conversationAudioMessagePlayer.playAudio(conversationId, audioMessageId)
        arrangement.withMessageObserveResult(
            audioMessageId,
            ObserveMessageByIdUseCase.Result.Failure(StorageFailure.Generic(RuntimeException()))
        )

        with(arrangement) {
            verify(exactly = 1) { mediaPlayer.reset() } // only before playing
            verify(exactly = 0) { servicesManager.stopPlayingAudioMessageService() }
        }
    }

    @Test
    fun givenSwitchedToAnotherAudioMessage_whenPreviousMessageIsDeleted_thenKeepPlayingCurrentOne() = runTest(dispatcher) {
        val firstAudioMessageId = "some-dummy-message-id-1"
        val secondAudioMessageId = "some-dummy-message-id-2"
        val conversationId = ConversationId("some-dummy-value", "some.dummy.domain")
        val (arrangement, conversationAudioMessagePlayer) = Arrangement(tempDir)
            .withAudioMediaPlayerReturningTotalTime(1000)
            .withSuccessfulAssetFetch()
            .withCurrentSession()
            .arrange()

        conversationAudioMessagePlayer.playAudio(conversationId, firstAudioMessageId)
        conversationAudioMessagePlayer.playAudio(conversationId, secondAudioMessageId)
        arrangement.withMessageDeletedForEveryone(firstAudioMessageId)

        with(arrangement) {
            // before playing each message and when switching from the first to the second one, not on the deletion
            verify(exactly = 3) { mediaPlayer.reset() }
            verify(exactly = 0) { servicesManager.stopPlayingAudioMessageService() }
        }
    }

    @Test
    fun givenMediaPlayerThrowsOnSetDataSource_whenPlayingAudio_thenEmitFailedStateInsteadOfCrashing() = runTest(dispatcher) {
        val audioMessageId = "some-dummy-message-id"
        val conversationId = ConversationId("some-dummy-value", "some.dummy.domain")
        val messageIdWrapper = MessageIdWrapper(conversationId, audioMessageId)
        val (arrangement, conversationAudioMessagePlayer) = Arrangement(tempDir)
            .withSuccessfulAssetFetch()
            .withCurrentSession()
            .withMediaPlayerThrowingOnSetDataSource(IllegalStateException())
            .arrange()

        conversationAudioMessagePlayer.observableAudioMessagesState.test {
            // skip first emit from onStart
            awaitItem()
            conversationAudioMessagePlayer.playAudio(conversationId, audioMessageId)

            awaitAndAssertStateUpdate { state ->
                assert(state[messageIdWrapper]!!.audioMediaPlayingState is AudioMediaPlayingState.Fetching)
            }
            awaitAndAssertStateUpdate { state ->
                assert(state[messageIdWrapper]!!.audioMediaPlayingState is AudioMediaPlayingState.SuccessfulFetching)
            }
            awaitAndAssertStateUpdate { state ->
                assert(state[messageIdWrapper]!!.audioMediaPlayingState is AudioMediaPlayingState.Failed)
            }

            cancelAndIgnoreRemainingEvents()
        }

        with(arrangement) {
            verify(exactly = 0) { mediaPlayer.start() }
            verify(exactly = 0) { servicesManager.startPlayingAudioMessageService() }
            verify(exactly = 1) { audioFocusHelper.abandon() }
        }
    }

    @Test
    fun givenPlayingAudioMessage_whenItsConversationIsLeft_thenPlaybackStopsAndIndicatorClears() = runTest(dispatcher) {
        val (arrangement, player) = playingConversation()

        player.playingAudioMessageFlow.test {
            player.playAudio(CONVERSATION_ID, AUDIO_MESSAGE_ID)
            val playing = awaitPlayingAudio { it.isPlaying() }
            assert(playing.state.isPlaying())
            cancelAndIgnoreRemainingEvents()
        }

        // Collector is gone, the same way the conversation screen is after navigation.
        // The list subscribes only afterwards and must not see "playing" or "paused".
        player.stopPlaybackForConversation(CONVERSATION_ID)

        player.playingAudioMessageFlow.test {
            assert(awaitItem() is PlayingAudioMessage.None)
            cancelAndIgnoreRemainingEvents()
        }

        with(arrangement) {
            verify(exactly = 2) { mediaPlayer.reset() } // once before start, once when stopping
            verify(exactly = 1) { servicesManager.stopPlayingAudioMessageService() }
            verify(exactly = 1) { audioFocusHelper.abandon() }
        }
    }

    @Test
    fun givenPausedAudioMessage_whenItsConversationIsLeft_thenPlaybackStopsAndIndicatorClears() = runTest(dispatcher) {
        val (arrangement, player) = playingConversation()

        player.playingAudioMessageFlow.test {
            player.playAudio(CONVERSATION_ID, AUDIO_MESSAGE_ID)
            awaitPlayingAudio { it.isPlaying() }
            player.resumeOrPauseCurrentAudioMessage()
            val paused = awaitPlayingAudio { it.audioMediaPlayingState is AudioMediaPlayingState.Paused }
            assert(paused.state.audioMediaPlayingState is AudioMediaPlayingState.Paused)
            cancelAndIgnoreRemainingEvents()
        }

        player.stopPlaybackForConversation(CONVERSATION_ID)

        player.playingAudioMessageFlow.test {
            assert(awaitItem() is PlayingAudioMessage.None)
            cancelAndIgnoreRemainingEvents()
        }

        with(arrangement) {
            verify(exactly = 1) { mediaPlayer.pause() }
            verify(exactly = 2) { mediaPlayer.reset() }
            verify(exactly = 1) { servicesManager.stopPlayingAudioMessageService() }
            // once when pausing, once when the leave stop abandons focus
            verify(exactly = 2) { audioFocusHelper.abandon() }
        }
    }

    @Test
    fun givenPlayingAudioMessage_whenScreenStaysForRotation_thenPlaybackContinues() = runTest(dispatcher) {
        val (arrangement, player) = playingConversation()

        // Rotation does not call stopPlaybackForConversation; the screen collector stays.
        player.playingAudioMessageFlow.test {
            player.playAudio(CONVERSATION_ID, AUDIO_MESSAGE_ID)
            val playing = awaitPlayingAudio { it.isPlaying() }
            assert(playing.state.isPlaying())
            cancelAndIgnoreRemainingEvents()
        }

        player.playingAudioMessageFlow.test {
            val stillPlaying = awaitPlayingAudio { it.isPlaying() }
            assert(stillPlaying.state.isPlaying())
            cancelAndIgnoreRemainingEvents()
        }

        with(arrangement) {
            verify(exactly = 0) { servicesManager.stopPlayingAudioMessageService() }
            verify(exactly = 0) { audioFocusHelper.abandon() }
            verify(exactly = 0) { mediaPlayer.pause() }
        }
    }

    @Test
    fun givenPlayingAudioMessage_whenAnotherConversationIsLeft_thenPlaybackContinues() = runTest(dispatcher) {
        val (arrangement, player) = playingConversation()

        player.playingAudioMessageFlow.test {
            player.playAudio(CONVERSATION_ID, AUDIO_MESSAGE_ID)
            awaitPlayingAudio { it.isPlaying() }
            cancelAndIgnoreRemainingEvents()
        }

        player.stopPlaybackForConversation(ConversationId("other-conversation", "other.domain"))

        player.playingAudioMessageFlow.test {
            val stillPlaying = awaitPlayingAudio { it.isPlaying() }
            assert(stillPlaying.conversationId == CONVERSATION_ID)
            cancelAndIgnoreRemainingEvents()
        }

        with(arrangement) {
            verify(exactly = 0) { servicesManager.stopPlayingAudioMessageService() }
        }
    }

    @Test
    fun givenAudioStillFetching_whenConversationIsLeft_thenFetchedAudioDoesNotStart() = runTest(dispatcher) {
        val assetFile = File(tempDir, "late-asset")
        assetFile.createNewFile()
        val fetch = CompletableDeferred<MessageAssetResult>()
        val (arrangement, player) = Arrangement(tempDir)
            .withCurrentSession()
            .arrange()
        coEvery {
            arrangement.getAssetMessage.invoke(any<ConversationId>(), any<String>())
        } returns fetch

        player.observableAudioMessagesState.test {
            awaitItem()
            val playJob = launch { player.playAudio(CONVERSATION_ID, AUDIO_MESSAGE_ID) }
            awaitAndAssertStateUpdate { state ->
                val fetching = state[MessageIdWrapper(CONVERSATION_ID, AUDIO_MESSAGE_ID)]
                assert(fetching!!.audioMediaPlayingState is AudioMediaPlayingState.Fetching)
            }

            player.stopPlaybackForConversation(CONVERSATION_ID)
            fetch.complete(
                MessageAssetResult.Success(
                    decodedAssetPath = assetFile.toOkioPath(),
                    assetSize = 0,
                    assetName = "late-asset",
                )
            )
            playJob.join()
            cancelAndIgnoreRemainingEvents()
        }

        verify(exactly = 0) { arrangement.mediaPlayer.start() }
    }

    @Test
    fun givenPlayingAudio_whenItCompletesAndANextMessageExists_thenThatMessageStarts() = runTest(dispatcher) {
        val nextMessageId = "next-audio-message"
        val (arrangement, player) = playingConversation()
        coEvery { arrangement.getNextAudio(CONVERSATION_ID, AUDIO_MESSAGE_ID) } returns
            GetNextAudioMessageInConversationUseCase.Result.Success(nextMessageId, "next-asset")

        player.playingAudioMessageFlow.test {
            player.playAudio(CONVERSATION_ID, AUDIO_MESSAGE_ID)
            val first = awaitPlayingMessage(AUDIO_MESSAGE_ID)
            assertEquals(AUDIO_MESSAGE_ID, first.messageId)

            arrangement.completePlayback()

            val next = awaitPlayingMessage(nextMessageId)
            assertEquals(CONVERSATION_ID, next.conversationId)
            cancelAndIgnoreRemainingEvents()
        }

        verify(exactly = 2) { arrangement.mediaPlayer.start() }
        verify(exactly = 0) { arrangement.servicesManager.stopPlayingAudioMessageService() }
    }

    @Test
    fun givenAutoPlaySearchInFlight_whenTheConversationIsLeft_thenTheNextMessageDoesNotStart() = runTest(dispatcher) {
        val next = CompletableDeferred<GetNextAudioMessageInConversationUseCase.Result>()
        val (arrangement, player) = playingConversation()
        coEvery { arrangement.getNextAudio(any(), any()) } coAnswers { next.await() }

        player.playingAudioMessageFlow.test {
            player.playAudio(CONVERSATION_ID, AUDIO_MESSAGE_ID)
            awaitPlayingMessage(AUDIO_MESSAGE_ID)
            arrangement.completePlayback()
            player.stopPlaybackForConversation(CONVERSATION_ID)
            next.complete(GetNextAudioMessageInConversationUseCase.Result.Success("next-audio-message", "next-asset"))
            cancelAndIgnoreRemainingEvents()
        }

        player.playingAudioMessageFlow.test {
            assertEquals(PlayingAudioMessage.None, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        verify(exactly = 1) { arrangement.mediaPlayer.start() }
        verify(exactly = 1) { arrangement.servicesManager.stopPlayingAudioMessageService() }
        verify(exactly = 1) { arrangement.audioFocusHelper.abandon() }
    }

    @Test
    fun givenAutoPlaySearchInFlight_whenAnotherMessageStarts_thenTheLateResultLeavesItPlaying() = runTest(dispatcher) {
        val next = CompletableDeferred<GetNextAudioMessageInConversationUseCase.Result>()
        val secondMessageId = "second-audio-message"
        val (arrangement, player) = playingConversation()
        coEvery { arrangement.getNextAudio(any(), any()) } coAnswers { next.await() }

        player.playingAudioMessageFlow.test {
            player.playAudio(CONVERSATION_ID, AUDIO_MESSAGE_ID)
            awaitPlayingMessage(AUDIO_MESSAGE_ID)
            arrangement.completePlayback()
            player.playAudio(CONVERSATION_ID, secondMessageId)
            val second = awaitPlayingMessage(secondMessageId)
            assertEquals(CONVERSATION_ID, second.conversationId)
            next.complete(GetNextAudioMessageInConversationUseCase.Result.Failure(StorageFailure.DataNotFound))
            cancelAndIgnoreRemainingEvents()
        }

        player.playingAudioMessageFlow.test {
            val stillPlaying = awaitPlayingMessage(secondMessageId)
            assertEquals(CONVERSATION_ID, stillPlaying.conversationId)
            cancelAndIgnoreRemainingEvents()
        }
        verify(exactly = 2) { arrangement.mediaPlayer.start() }
        verify(exactly = 0) { arrangement.servicesManager.stopPlayingAudioMessageService() }
        verify(exactly = 0) { arrangement.audioFocusHelper.abandon() }
    }

    @Test
    fun givenStopQueuedBehindANewPlay_whenTheFirstFetchFinishes_thenTheNewPlayKeepsRunning() = runTest(dispatcher) {
        val assetFile = File(tempDir, "queued-asset")
        assetFile.createNewFile()
        val success = MessageAssetResult.Success(
            decodedAssetPath = assetFile.toOkioPath(),
            assetSize = 0,
            assetName = "queued-asset",
        )
        val firstFetch = CompletableDeferred<MessageAssetResult>()
        val secondMessageId = "second-audio-message"
        val (arrangement, player) = Arrangement(tempDir)
            .withAudioMediaPlayerReturningTotalTime(1000)
            .withCurrentSession()
            .withMediaPlayerPlaying()
            .arrange()
        coEvery { arrangement.getAssetMessage.invoke(any<ConversationId>(), eq(AUDIO_MESSAGE_ID)) } returns firstFetch
        coEvery { arrangement.getAssetMessage.invoke(any<ConversationId>(), eq(secondMessageId)) } returns
            CompletableDeferred(success)

        player.playingAudioMessageFlow.test {
            val firstPlay = launch { player.playAudio(CONVERSATION_ID, AUDIO_MESSAGE_ID) }
            awaitPlayingMessage(AUDIO_MESSAGE_ID) {
                it.audioMediaPlayingState is AudioMediaPlayingState.Fetching
            }
            val secondPlay = launch { player.playAudio(CONVERSATION_ID, secondMessageId) }
            player.stopPlaybackForConversation(CONVERSATION_ID)
            firstFetch.complete(success)
            firstPlay.join()
            secondPlay.join()
            val playing = awaitPlayingMessage(secondMessageId)
            assertEquals(CONVERSATION_ID, playing.conversationId)
            cancelAndIgnoreRemainingEvents()
        }

        verify(exactly = 1) { arrangement.mediaPlayer.start() }
        verify(exactly = 0) { arrangement.servicesManager.stopPlayingAudioMessageService() }
        verify(exactly = 0) { arrangement.audioFocusHelper.abandon() }
    }

    @Test
    fun givenStopInProgress_whenTheSameMessageStartsAgain_thenItIsPreparedBeforeStart() = runTest(dispatcher) {
        var prepared = false
        var armReplay = false
        val (arrangement, player) = Arrangement(tempDir)
            .withAudioMediaPlayerReturningTotalTime(1000)
            .withSuccessfulAssetFetch()
            .withCurrentSession()
            .arrange()
        every { arrangement.mediaPlayer.isPlaying } returns false
        every { arrangement.mediaPlayer.prepare() } answers { prepared = true }
        every { arrangement.mediaPlayer.reset() } answers {
            prepared = false
            if (armReplay) {
                armReplay = false
                arrangement.playerScope.launch {
                    player.playAudio(CONVERSATION_ID, AUDIO_MESSAGE_ID)
                }
            }
        }
        every { arrangement.mediaPlayer.start() } answers {
            if (!prepared) throw IllegalStateException("start without prepare")
        }

        player.playingAudioMessageFlow.test {
            player.playAudio(CONVERSATION_ID, AUDIO_MESSAGE_ID)
            awaitPlayingAudio { it.isPlaying() }
            armReplay = true
            player.stopPlaybackForConversation(CONVERSATION_ID)
            val restarted = awaitPlayingAudio { it.isPlaying() }
            assertEquals(AUDIO_MESSAGE_ID, restarted.messageId)
            cancelAndIgnoreRemainingEvents()
        }

        verify(exactly = 2) { arrangement.mediaPlayer.prepare() }
        verify(exactly = 2) { arrangement.mediaPlayer.start() }
        verify(exactly = 1) { arrangement.audioFocusHelper.abandon() }
        verify(exactly = 2) { arrangement.audioFocusHelper.request() }
    }

    @Test
    fun givenPlayingAudio_whenTheConversationIsLeft_thenTheDeletionObserverIsCancelled() = runTest(dispatcher) {
        val subscriptions = AtomicInteger(0)
        val (arrangement, player) = playingConversation()
        coEvery { arrangement.coreLogic.getSessionScope(any()).messages.observeMessageById(any(), any()) } returns flow {
            subscriptions.incrementAndGet()
            try {
                awaitCancellation()
            } finally {
                subscriptions.decrementAndGet()
            }
        }

        player.playingAudioMessageFlow.test {
            player.playAudio(CONVERSATION_ID, AUDIO_MESSAGE_ID)
            awaitPlayingAudio { it.isPlaying() }
            assertEquals(1, subscriptions.get())
            cancelAndIgnoreRemainingEvents()
        }

        assertEquals(1, subscriptions.get())
        player.stopPlaybackForConversation(CONVERSATION_ID)
        assertEquals(0, subscriptions.get())
    }

    @Test
    fun givenAutoPlayAlreadyApproved_whenTheConversationIsLeft_thenTheSuccessorDoesNotStart() = runTest(dispatcher) {
        val nextMessageId = "next-audio-message"
        val assetFile = File(tempDir, "next-asset")
        assetFile.createNewFile()
        val nextFetch = CompletableDeferred<MessageAssetResult>()
        val (arrangement, player) = playingConversation()
        coEvery { arrangement.getNextAudio(CONVERSATION_ID, AUDIO_MESSAGE_ID) } returns
            GetNextAudioMessageInConversationUseCase.Result.Success(nextMessageId, "next-asset")
        coEvery { arrangement.getAssetMessage.invoke(any<ConversationId>(), eq(nextMessageId)) } returns nextFetch

        player.playingAudioMessageFlow.test {
            player.playAudio(CONVERSATION_ID, AUDIO_MESSAGE_ID)
            awaitPlayingMessage(AUDIO_MESSAGE_ID)
            arrangement.completePlayback()
            player.stopPlaybackForConversation(CONVERSATION_ID)
            nextFetch.complete(
                MessageAssetResult.Success(
                    decodedAssetPath = assetFile.toOkioPath(),
                    assetSize = 0,
                    assetName = "next-asset",
                )
            )
            cancelAndIgnoreRemainingEvents()
        }

        player.playingAudioMessageFlow.test {
            assertEquals(PlayingAudioMessage.None, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        verify(exactly = 1) { arrangement.mediaPlayer.start() }
        verify(exactly = 1) { arrangement.servicesManager.stopPlayingAudioMessageService() }
        verify(exactly = 1) { arrangement.audioFocusHelper.abandon() }
    }

    @Test
    fun givenAutoPlayAlreadyApproved_whenTheUserStartsPlaybackAfterLeaving_thenThatPlaybackContinues() =
        runTest(dispatcher) {
            val nextMessageId = "next-audio-message"
            val explicitMessageId = "explicit-audio-message"
            val assetFile = File(tempDir, "next-asset")
            assetFile.createNewFile()
            val nextFetch = CompletableDeferred<MessageAssetResult>()
            val (arrangement, player) = playingConversation()
            coEvery { arrangement.getNextAudio(CONVERSATION_ID, AUDIO_MESSAGE_ID) } returns
                GetNextAudioMessageInConversationUseCase.Result.Success(nextMessageId, "next-asset")
            coEvery { arrangement.getAssetMessage.invoke(any<ConversationId>(), eq(nextMessageId)) } returns nextFetch

            player.playingAudioMessageFlow.test {
                player.playAudio(CONVERSATION_ID, AUDIO_MESSAGE_ID)
                awaitPlayingMessage(AUDIO_MESSAGE_ID)
                arrangement.completePlayback()
                player.stopPlaybackForConversation(CONVERSATION_ID)
                val explicit = launch { player.playAudio(CONVERSATION_ID, explicitMessageId) }
                nextFetch.complete(
                    MessageAssetResult.Success(
                        decodedAssetPath = assetFile.toOkioPath(),
                        assetSize = 0,
                        assetName = "next-asset",
                    )
                )
                explicit.join()
                val playing = awaitPlayingMessage(explicitMessageId)
                assertEquals(CONVERSATION_ID, playing.conversationId)
                cancelAndIgnoreRemainingEvents()
            }

            verify(exactly = 2) { arrangement.mediaPlayer.start() }
            verify(exactly = 1) { arrangement.servicesManager.stopPlayingAudioMessageService() }
        }

    @Test
    fun givenPlayingAudio_whenTheFollowingMessageFailsToLoad_thenTheForegroundIsReleased() = runTest(dispatcher) {
        val (arrangement, player) = playingConversation()
        coEvery { arrangement.getAssetMessage.invoke(any<ConversationId>(), eq("broken-audio")) } returns
            CompletableDeferred(
                MessageAssetResult.Failure(NetworkFailure.NoNetworkConnection(null), false)
            )

        player.playingAudioMessageFlow.test {
            player.playAudio(CONVERSATION_ID, AUDIO_MESSAGE_ID)
            awaitPlayingMessage(AUDIO_MESSAGE_ID)
            assertEquals(true, player.hasActivePlayback())
            player.playAudio(CONVERSATION_ID, "broken-audio")
            cancelAndIgnoreRemainingEvents()
        }

        assertEquals(false, player.hasActivePlayback())
        verify(exactly = 1) { arrangement.servicesManager.stopPlayingAudioMessageService() }
        verify(exactly = 1) { arrangement.audioFocusHelper.abandon() }
    }

    @Test
    fun givenFocusLossForTheCurrentMessage_whenAnotherMessageHasStarted_thenTheLateEventDoesNotPauseIt() =
        runTest(dispatcher) {
            val secondMessageId = "second-audio-message"
            val firstFetch = CompletableDeferred<MessageAssetResult>()
            val secondFetch = CompletableDeferred<MessageAssetResult>()
            val assetFile = File(tempDir, "focus-asset")
            assetFile.createNewFile()
            val success = MessageAssetResult.Success(
                decodedAssetPath = assetFile.toOkioPath(),
                assetSize = 0,
                assetName = "focus-asset",
            )
            val (arrangement, player) = Arrangement(tempDir)
                .withAudioMediaPlayerReturningTotalTime(1000)
                .withAudioMediaPlayerReturningParams()
                .withCurrentSession()
                .withMediaPlayerPlaying()
                .arrange()
            coEvery { arrangement.getAssetMessage.invoke(any<ConversationId>(), eq(AUDIO_MESSAGE_ID)) } returns firstFetch
            coEvery { arrangement.getAssetMessage.invoke(any<ConversationId>(), eq(secondMessageId)) } returns secondFetch

            player.playingAudioMessageFlow.test {
                val firstPlay = launch { player.playAudio(CONVERSATION_ID, AUDIO_MESSAGE_ID) }
                val secondPlay = launch { player.playAudio(CONVERSATION_ID, secondMessageId) }
                arrangement.pauseFromAudioFocus()
                firstFetch.complete(success)
                secondFetch.complete(success)
                firstPlay.join()
                secondPlay.join()
                cancelAndIgnoreRemainingEvents()
            }

            verify(exactly = 0) { arrangement.mediaPlayer.pause() }
            verify(exactly = 2) { arrangement.mediaPlayer.start() }
        }

    private fun playingConversation(): Pair<Arrangement, ConversationAudioMessagePlayer> =
        Arrangement(tempDir)
            .withAudioMediaPlayerReturningTotalTime(1000)
            .withSuccessfulAssetFetch()
            .withCurrentSession()
            .withMediaPlayerPlaying()
            .arrange()

    private suspend fun TurbineTestContext<PlayingAudioMessage>.awaitPlayingAudio(
        predicate: (AudioState) -> Boolean,
    ): PlayingAudioMessage.Some = awaitAudio(messageId = null, predicate = predicate)

    private suspend fun TurbineTestContext<PlayingAudioMessage>.awaitPlayingMessage(
        messageId: String,
        predicate: (AudioState) -> Boolean = { it.isPlaying() },
    ): PlayingAudioMessage.Some = awaitAudio(messageId, predicate)

    private suspend fun TurbineTestContext<PlayingAudioMessage>.awaitAudio(
        messageId: String?,
        predicate: (AudioState) -> Boolean,
    ): PlayingAudioMessage.Some {
        repeat(12) {
            val item = awaitItem()
            if (
                item is PlayingAudioMessage.Some &&
                (messageId == null || item.messageId == messageId) &&
                predicate(item.state)
            ) {
                return item
            }
        }
        error("voice message did not reach the expected playback state")
    }

    private suspend fun <T> TurbineTestContext<T>.awaitAndAssertStateUpdate(assertion: (T) -> Unit) {
        val state = awaitItem()
        assert(state != null)

        assertion(state)
    }
}

class Arrangement(private val tempDir: File) {

    @MockK
    lateinit var context: Context

    @MockK
    lateinit var coreLogic: CoreLogic

    @MockK
    lateinit var mediaPlayer: MediaPlayer

    @MockK
    lateinit var servicesManager: ServicesManager

    @MockK
    lateinit var audioFocusHelper: AudioFocusHelper

    @MockK
    lateinit var getAssetMessage: GetMessageAssetUseCase

    @MockK
    lateinit var getMessageById: GetMessageByIdUseCase

    @MockK
    lateinit var getNextAudio: GetNextAudioMessageInConversationUseCase

    private val observedMessages = mutableMapOf<String, MutableStateFlow<ObserveMessageByIdUseCase.Result>>()

    private val onCompletion = slot<MediaPlayer.OnCompletionListener>()
    private val onPauseAudio = slot<() -> Unit>()
    private val onResumeAudio = slot<() -> Unit>()

    private val testScope: CoroutineScope = CoroutineScope(dispatcher)

    val playerScope: CoroutineScope
        get() = testScope

    private val conversationAudioMessagePlayer by lazy {
        ConversationAudioMessagePlayer(
            context = context,
            audioMediaPlayer = mediaPlayer,
            servicesManager = lazyOf(servicesManager),
            audioFocusHelper = audioFocusHelper,
            coreLogic = coreLogic,
            scope = testScope,
            dispatchers = TestDispatcherProvider(dispatcher),
        )
    }

    init {
        MockKAnnotations.init(this, relaxed = true)

        every { coreLogic.getSessionScope(any()).messages.getAssetMessage } returns getAssetMessage
        every { coreLogic.getSessionScope(any()).messages.getMessageById } returns getMessageById
        val senderNameByMessageId = mockk<GetSenderNameByMessageIdUseCase>()
        coEvery { senderNameByMessageId(any(), any()) } returns GetSenderNameByMessageIdUseCase.Result.Success("sender")
        every { coreLogic.getSessionScope(any()).messages.getSenderNameByMessageId } returns senderNameByMessageId
        coEvery { coreLogic.getSessionScope(any()).messages.observeMessageById(any(), any()) } answers {
            observedMessageFlow(secondArg())
        }
        every { coreLogic.getSessionScope(any()).messages.getNextAudioMessageInConversation } returns getNextAudio
        coEvery { getNextAudio(any(), any()) } returns GetNextAudioMessageInConversationUseCase.Result.Failure(
            StorageFailure.DataNotFound
        )
        every { mediaPlayer.setOnCompletionListener(capture(onCompletion)) } just Runs
        every { mediaPlayer.currentPosition } returns 100

        every { servicesManager.stopPlayingAudioMessageService() } returns Unit
        every { servicesManager.startPlayingAudioMessageService() } returns Unit

        every { audioFocusHelper.setListener(capture(onPauseAudio), capture(onResumeAudio)) } just Runs
        every { audioFocusHelper.abandon() } returns Unit
        every { audioFocusHelper.request() } returns true
    }

    fun completePlayback() {
        onCompletion.captured.onCompletion(mediaPlayer)
    }

    fun pauseFromAudioFocus() {
        onPauseAudio.captured.invoke()
    }

    fun resumeFromAudioFocus() {
        onResumeAudio.captured.invoke()
    }

    fun withCurrentSession() = apply {
        coEvery { coreLogic.getGlobalScope().session.currentSession.invoke() } returns CurrentSessionResult.Success(
            AccountInfo.Valid(UserId("some-user-value", "some.user.domain"))
        )
    }

    fun withSuccessfulAssetFetch(fileExists: Boolean = true) = apply {
        val assetFile = File(tempDir, "some-dummy-asset-name")
        if (fileExists) {
            assetFile.createNewFile()
        } else {
            assetFile.delete()
        }
        coEvery {
            getAssetMessage.invoke(any<ConversationId>(), any<String>())
        } returns CompletableDeferred(
            MessageAssetResult.Success(
                decodedAssetPath = assetFile.toOkioPath(),
                assetSize = 0,
                assetName = "some-dummy-asset-name"
            )
        )
    }

    private fun observedMessageFlow(messageId: String) = observedMessages.getOrPut(messageId) {
        MutableStateFlow(ObserveMessageByIdUseCase.Result.Success(TestMessage.ASSET_MESSAGE.copy(id = messageId)))
    }

    fun withMessageObserveResult(messageId: String, result: ObserveMessageByIdUseCase.Result) = apply {
        observedMessageFlow(messageId).value = result
    }

    fun withMessageDeletedForEveryone(messageId: String) = withMessageObserveResult(
        messageId,
        ObserveMessageByIdUseCase.Result.Success(
            TestMessage.ASSET_MESSAGE.copy(id = messageId, visibility = Message.Visibility.DELETED)
        )
    )

    fun withFailedAssetFetch() = apply {
        coEvery {
            getAssetMessage.invoke(any<ConversationId>(), any<String>())
        } returns CompletableDeferred(
            MessageAssetResult.Failure(NetworkFailure.NoNetworkConnection(null), false)
        )
    }

    fun withMediaPlayerThrowingOnSetDataSource(error: Throwable) = apply {
        every { mediaPlayer.setDataSource(any<Context>(), any<Uri>()) } throws error
    }

    fun withMediaPlayerPlaying() = apply {
        every { mediaPlayer.isPlaying } returns true
    }

    fun withMediaPlayerStopped() = apply {
        every { mediaPlayer.isPlaying } returns false
    }

    fun withAudioMediaPlayerReturningTotalTime(total: Int) = apply {
        every { mediaPlayer.duration } returns total
    }

    fun withAudioMediaPlayerReturningParams(params: PlaybackParams = PlaybackParams()) = apply {
        every { mediaPlayer.playbackParams } returns params
    }

    fun arrange() = this to conversationAudioMessagePlayer
}
