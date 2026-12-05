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
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.impl.annotations.MockK
import io.mockk.mockk
import io.mockk.CapturingSlot
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toOkioPath
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

private val dispatcher = UnconfinedTestDispatcher()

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
    fun givenPlayingAudio_whenForceStopped_thenNextMessageDoesNotAutoplay() = runTest(dispatcher) {
        assertForceStopPreventsAutoplay(pauseBeforeStop = false)
    }

    @Test
    fun givenPausedAudio_whenForceStopped_thenNextMessageDoesNotAutoplay() = runTest(dispatcher) {
        assertForceStopPreventsAutoplay(pauseBeforeStop = true)
    }

    private suspend fun assertForceStopPreventsAutoplay(pauseBeforeStop: Boolean) {
        val messageId = "some-dummy-message-id"
        val conversationId = ConversationId("some-dummy-value", "some.dummy.domain")
        val message = MessageIdWrapper(conversationId, messageId)
        val nextAudio = mockk<GetNextAudioMessageInConversationUseCase>()
        val completion = slot<MediaPlayer.OnCompletionListener>()
        val (arrangement, player) = Arrangement(tempDir)
            .withAudioMediaPlayerReturningTotalTime(1000)
            .withSuccessfulAssetFetch()
            .withCurrentSession()
            .arrange()
        every { arrangement.coreLogic.getSessionScope(any()).messages.getNextAudioMessageInConversation } returns nextAudio
        coEvery { nextAudio(any(), any()) } returns GetNextAudioMessageInConversationUseCase.Result.Success("next-message", "")
        if (pauseBeforeStop) every { arrangement.mediaPlayer.isPlaying } returns true
        verify { arrangement.mediaPlayer.setOnCompletionListener(capture(completion)) }

        player.observableAudioMessagesState.test {
            awaitItem()
            assertEquals(null, player.currentPlayingOrPausedMessage())
            player.playAudio(conversationId, messageId)
            if (pauseBeforeStop) player.playAudio(conversationId, messageId)
            assertEquals(message, player.currentPlayingOrPausedMessage())
            player.forceToStopCurrentAudioMessage()
            assertEquals(null, player.currentPlayingOrPausedMessage())
            completion.captured.onCompletion(arrangement.mediaPlayer)
            cancelAndIgnoreRemainingEvents()
        }

        coVerify(exactly = 0) { nextAudio(any(), any()) }
        coVerify(exactly = 1) { arrangement.getAssetMessage.invoke(any<ConversationId>(), any<String>()) }
        verify(exactly = 1) { arrangement.mediaPlayer.start() }
        verify(exactly = if (pauseBeforeStop) 1 else 0) { arrangement.mediaPlayer.pause() }
        verify(exactly = 1) { arrangement.servicesManager.stopPlayingAudioMessageService() }
    }

    @Test
    fun givenLeaveCaptured_whenTheSameMessageStartsAgainBeforeStop_thenTheStaleStopDoesNothing() = runTest(dispatcher) {
        val conversationId = ConversationId("some-dummy-value", "some.dummy.domain")
        val messageId = "same-message"
        val (arrangement, player) = playingArrangement()
        val stopGate = CompletableDeferred<Unit>()

        player.observableAudioMessagesState.test {
            awaitItem()
            player.playAudio(conversationId, messageId)
            val captured = player.leavePlayback(conversationId)
            assertNotNull(captured)
            val stop = launch {
                stopGate.await()
                player.stopIfStill(captured!!)
            }
            // Same message, new playAudio: generation moves, so the captured stop must not apply.
            player.playAudio(conversationId, messageId)
            stopGate.complete(Unit)
            stop.join()
            cancelAndIgnoreRemainingEvents()
        }

        assertEquals(MessageIdWrapper(conversationId, messageId), player.currentPlayingOrPausedMessage())
        verify(exactly = 2) { arrangement.mediaPlayer.start() }
        verify(exactly = 1) { arrangement.mediaPlayer.reset() }
        verify(exactly = 0) { arrangement.servicesManager.stopPlayingAudioMessageService() }
        verify(exactly = 0) { arrangement.audioFocusHelper.abandon() }
    }

    @Test
    fun givenLeaveCaptured_whenAnotherChatStartsBeforeStop_thenThatChatKeepsPlaying() = runTest(dispatcher) {
        val chatA = ConversationId("chat-a", "wire.test")
        val chatB = ConversationId("chat-b", "wire.test")
        val (arrangement, player) = playingArrangement()
        val stopGate = CompletableDeferred<Unit>()

        player.observableAudioMessagesState.test {
            awaitItem()
            player.playAudio(chatA, "message-a")
            val captured = player.leavePlayback(chatA)
            assertNotNull(captured)
            val stop = launch {
                stopGate.await()
                player.stopIfStill(captured!!)
            }
            player.playAudio(chatB, "message-b")
            stopGate.complete(Unit)
            stop.join()
            cancelAndIgnoreRemainingEvents()
        }

        assertEquals(MessageIdWrapper(chatB, "message-b"), player.currentPlayingOrPausedMessage())
        verify(exactly = 2) { arrangement.mediaPlayer.start() }
        verify(exactly = 3) { arrangement.mediaPlayer.reset() }
        verify(exactly = 0) { arrangement.servicesManager.stopPlayingAudioMessageService() }
    }

    @Test
    fun givenFetchInProgress_whenLeaveStopsBeforeTheAssetReturns_thenPlaybackDoesNotStart() = runTest(dispatcher) {
        val conversationId = ConversationId("some-dummy-value", "some.dummy.domain")
        val assetFile = File(tempDir, "leave-fetch").apply { createNewFile() }
        val gate = CompletableDeferred<MessageAssetResult>()
        val (arrangement, player) = Arrangement(tempDir)
            .withCurrentSession()
            .withAudioMediaPlayerReturningTotalTime(1000)
            .withAudioMediaPlayerReturningParams()
            .arrange()
        coEvery {
            arrangement.getAssetMessage.invoke(any<ConversationId>(), any<String>())
        } returns gate

        player.observableAudioMessagesState.test {
            awaitItem()
            val playing = launch { player.playAudio(conversationId, "fetching-message") }
            awaitItem()
            val captured = player.leavePlayback(conversationId)
            assertNotNull(captured)
            player.stopIfStill(captured!!)
            assertNull(player.leavePlayback(conversationId))
            gate.complete(MessageAssetResult.Success(assetFile.toOkioPath(), 1, "leave-fetch"))
            playing.join()
            cancelAndIgnoreRemainingEvents()
        }

        verify(exactly = 0) { arrangement.mediaPlayer.start() }
        verify(exactly = 0) { arrangement.servicesManager.startPlayingAudioMessageService() }
    }

    @Test
    fun givenPlayingAudio_whenLeaveStops_thenTheListFlowShowsNoPlayback() = runTest(dispatcher) {
        assertLeaveClearsListPlayback(pauseBeforeStop = false)
    }

    @Test
    fun givenPausedAudio_whenLeaveStops_thenTheListFlowShowsNoPlayback() = runTest(dispatcher) {
        assertLeaveClearsListPlayback(pauseBeforeStop = true)
    }

    @Test
    fun givenNextSearchSuspended_whenLeaveStopsSynchronouslyBeforeItReturns_thenTheNextMessageDoesNotStart() =
        runTest(dispatcher) {
            val conversationId = ConversationId("some-dummy-value", "some.dummy.domain")
            val messageId = "message-a"
            val searchGate = CompletableDeferred<GetNextAudioMessageInConversationUseCase.Result>()
            val (arrangement, player) = playingArrangement()
            val (nextAudio, completion) = arrangement.captureSuspendedNextAudio(searchGate)

            player.playAudio(conversationId, messageId)
            completion.captured.onCompletion(arrangement.mediaPlayer)
            val captured = player.leavePlayback(conversationId)
            assertNotNull(captured)
            assertEquals(true, player.stopLeaving(captured!!))
            searchGate.complete(GetNextAudioMessageInConversationUseCase.Result.Success("next-message", ""))

            assertNull(player.currentPlayingOrPausedMessage())
            coVerify(exactly = 1) { nextAudio(any(), any()) }
            coVerify(exactly = 1) { arrangement.getAssetMessage.invoke(any<ConversationId>(), any<String>()) }
            verify(exactly = 1) { arrangement.mediaPlayer.start() }
            verify(exactly = 1) { arrangement.servicesManager.stopPlayingAudioMessageService() }
        }

    @Test
    fun givenNextSearchSuspended_whenAnotherChatPlaysBeforeItFindsNothing_thenThatChatKeepsPlaying() = runTest(dispatcher) {
        val chatA = ConversationId("chat-a", "wire.test")
        val chatB = ConversationId("chat-b", "wire.test")
        val searchGate = CompletableDeferred<GetNextAudioMessageInConversationUseCase.Result>()
        val (arrangement, player) = playingArrangement()
        val (nextAudio, completion) = arrangement.captureSuspendedNextAudio(searchGate)

        player.playAudio(chatA, "message-a")
        completion.captured.onCompletion(arrangement.mediaPlayer)
        player.playAudio(chatB, "message-b")
        searchGate.complete(GetNextAudioMessageInConversationUseCase.Result.Failure(StorageFailure.DataNotFound))

        assertEquals(MessageIdWrapper(chatB, "message-b"), player.currentPlayingOrPausedMessage())
        coVerify(exactly = 1) { nextAudio(any(), any()) }
        verify(exactly = 2) { arrangement.mediaPlayer.start() }
        verify(exactly = 0) { arrangement.servicesManager.stopPlayingAudioMessageService() }
    }

    @Test
    fun givenAutoplaySuspendedInStop_whenTheChatIsLeft_thenTheNextMessageDoesNotStart() = runTest(dispatcher) {
        val conversationId = ConversationId("some-dummy-value", "some.dummy.domain")
        val messageId = "message-a"
        val (arrangement, player) = playingArrangement()
        val nextAudio = mockk<GetNextAudioMessageInConversationUseCase>()
        val completion = slot<MediaPlayer.OnCompletionListener>()
        every { arrangement.coreLogic.getSessionScope(any()).messages.getNextAudioMessageInConversation } returns nextAudio
        coEvery { nextAudio(any(), any()) } returns GetNextAudioMessageInConversationUseCase.Result.Success("next-message", "")
        verify { arrangement.mediaPlayer.setOnCompletionListener(capture(completion)) }

        player.observableAudioMessagesState.test {
            awaitItem()
            player.playAudio(conversationId, messageId)
            cancelAndIgnoreRemainingEvents()
        }
        completion.captured.onCompletion(arrangement.mediaPlayer)
        val captured = player.leavePlayback(conversationId)
        assertNotNull(captured)
        player.cancelOrderedPlayback(conversationId)
        assertEquals(true, player.stopLeaving(captured!!))
        player.observableAudioMessagesState.test { cancelAndIgnoreRemainingEvents() }

        assertNull(player.currentPlayingOrPausedMessage())
        coVerify(exactly = 1) { arrangement.getAssetMessage.invoke(any<ConversationId>(), any<String>()) }
        verify(exactly = 1) { arrangement.mediaPlayer.start() }
        verify(exactly = 1) { arrangement.servicesManager.startPlayingAudioMessageService() }
        verify(exactly = 1) { arrangement.servicesManager.stopPlayingAudioMessageService() }
    }

    @Test
    fun givenAutoplaySuspendedInCurrentSession_whenTheChatIsLeft_thenTheNextMessageDoesNotStart() = runTest(dispatcher) {
        val conversationId = ConversationId("some-dummy-value", "some.dummy.domain")
        val messageId = "message-a"
        val sessionGate = CompletableDeferred<CurrentSessionResult>()
        val success = CurrentSessionResult.Success(AccountInfo.Valid(UserId("some-user-value", "some.user.domain")))
        var sessionCalls = 0
        val (arrangement, player) = playingArrangement()
        val nextAudio = mockk<GetNextAudioMessageInConversationUseCase>()
        val completion = slot<MediaPlayer.OnCompletionListener>()
        every { arrangement.coreLogic.getSessionScope(any()).messages.getNextAudioMessageInConversation } returns nextAudio
        coEvery { nextAudio(any(), any()) } returns GetNextAudioMessageInConversationUseCase.Result.Success("next-message", "")
        coEvery { arrangement.coreLogic.getGlobalScope().session.currentSession.invoke() } coAnswers {
            sessionCalls += 1
            if (sessionCalls >= 3) sessionGate.await() else success
        }
        verify { arrangement.mediaPlayer.setOnCompletionListener(capture(completion)) }

        player.observableAudioMessagesState.test {
            awaitItem()
            player.playAudio(conversationId, messageId)
            completion.captured.onCompletion(arrangement.mediaPlayer)
            assertNull(player.leavePlayback(conversationId))
            verify(exactly = 1) { arrangement.mediaPlayer.start() }
            player.cancelOrderedPlayback(conversationId)
            sessionGate.complete(success)
            assertNull(player.currentPlayingOrPausedMessage())
            player.playAudio(conversationId, "next-message")
            assertEquals(MessageIdWrapper(conversationId, "next-message"), player.currentPlayingOrPausedMessage())
            cancelAndIgnoreRemainingEvents()
        }

        coVerify(exactly = 2) { arrangement.getAssetMessage.invoke(any<ConversationId>(), any<String>()) }
        verify(exactly = 2) { arrangement.mediaPlayer.start() }
        verify(exactly = 2) { arrangement.servicesManager.startPlayingAudioMessageService() }
        verify(exactly = 1) { arrangement.servicesManager.stopPlayingAudioMessageService() }
    }

    @Test
    fun givenPlaybackInAnotherChat_whenThisChatCancelsTheOrder_thenThatPlaybackContinues() = runTest(dispatcher) {
        val chatA = ConversationId("chat-a", "wire.test")
        val chatB = ConversationId("chat-b", "wire.test")
        val (arrangement, player) = playingArrangement()

        player.observableAudioMessagesState.test {
            awaitItem()
            player.playAudio(chatB, "message-b")
            player.cancelOrderedPlayback(chatA)
            assertEquals(MessageIdWrapper(chatB, "message-b"), player.currentPlayingOrPausedMessage())
            cancelAndIgnoreRemainingEvents()
        }

        verify(exactly = 0) { arrangement.servicesManager.stopPlayingAudioMessageService() }
    }

    @Test
    fun givenPausedPlayback_whenTheTaskIsRemoved_thenPlayerServiceAndFocusStop() = runTest(dispatcher) {
        val conversationId = ConversationId("some-dummy-value", "some.dummy.domain")
        val (arrangement, player) = playingArrangement()
        player.playAudio(conversationId, "message-a")
        every { arrangement.mediaPlayer.isPlaying } returns true
        player.playAudio(conversationId, "message-a")
        assertNotNull(player.currentPlayingOrPausedMessage())

        player.stopBecauseTaskRemoved()

        assertNull(player.currentPlayingOrPausedMessage())
        verify(exactly = 1) { arrangement.servicesManager.stopPlayingAudioMessageService() }
        verify(exactly = 2) { arrangement.audioFocusHelper.abandon() }
        verify(exactly = 2) { arrangement.mediaPlayer.reset() }
    }

    @Test
    fun givenStaleStartAfterReset_whenDurationThrows_thenBIsNotResetAndFocusStays() = runTest(dispatcher) {
        val chatA = ConversationId("chat-a", "wire.test")
        val chatB = ConversationId("chat-b", "wire.test")
        val (arrangement, player) = playingArrangement()
        var durations = 0
        every { arrangement.mediaPlayer.duration } answers {
            durations += 1
            if (durations > 1) throw IllegalStateException("idle after reset")
            1000
        }
        var handoff = false
        every { arrangement.mediaPlayer.start() } answers {
            if (handoff) return@answers
            handoff = true
            // A is inside startPlayback. B takes the player before A reaches duration.
            runBlocking { player.playAudio(chatB, "message-b") }
        }

        player.playAudio(chatA, "message-a")

        assertEquals(MessageIdWrapper(chatB, "message-b"), player.currentPlayingOrPausedMessage())
        assertEquals(1, durations)
        verify(exactly = 0) { arrangement.audioFocusHelper.abandon() }
        verify(exactly = 0) { arrangement.servicesManager.stopPlayingAudioMessageService() }
        verify(exactly = 3) { arrangement.mediaPlayer.reset() }
        verify(exactly = 1) { arrangement.servicesManager.startPlayingAudioMessageService() }
    }

    @Test
    fun givenPlayForChatBSuspendedInStopOfA_whenAIsLeft_thenBPlays() = runTest(dispatcher) {
        val chatA = ConversationId("chat-a", "wire.test")
        val chatB = ConversationId("chat-b", "wire.test")
        val hold = CompletableDeferred<Unit>()
        var armed = false
        val (arrangement, player) = playingArrangement()
        player.suspendOnStateEmit = {
            if (armed) {
                armed = false
                hold.await()
            }
        }

        player.playAudio(chatA, "message-a")
        armed = true
        val playingB = launch { player.playAudio(chatB, "message-b") }
        assertEquals(MessageIdWrapper(chatA, "message-a"), player.currentPlayingOrPausedMessage())
        val captured = player.leavePlayback(chatA)
        assertNotNull(captured)
        player.cancelOrderedPlayback(chatA)
        assertEquals(true, player.stopLeaving(captured!!))
        hold.complete(Unit)
        playingB.join()

        assertEquals(MessageIdWrapper(chatB, "message-b"), player.currentPlayingOrPausedMessage())
        coVerify(exactly = 2) { arrangement.getAssetMessage.invoke(any<ConversationId>(), any<String>()) }
        verify(exactly = 2) { arrangement.mediaPlayer.start() }
        verify(exactly = 1) { arrangement.servicesManager.stopPlayingAudioMessageService() }
        verify(exactly = 2) { arrangement.servicesManager.startPlayingAudioMessageService() }
    }

    @Test
    fun givenFocusLossAfterChatStop_whenAnotherChatPlays_thenTheStaleCallbackDoesNotTouchThePlayer() = runTest(dispatcher) {
        val chatA = ConversationId("chat-a", "wire.test")
        val chatB = ConversationId("chat-b", "wire.test")
        val (arrangement, player) = playingArrangement()

        player.playAudio(chatA, "message-a")
        val pauseA = arrangement.focusPauses.first()
        val resumeA = arrangement.focusResumes.first()
        val captured = player.leavePlayback(chatA)
        assertNotNull(captured)
        assertEquals(true, player.stopLeaving(captured!!))
        pauseA.invoke()
        resumeA.invoke()
        verify(exactly = 0) { arrangement.mediaPlayer.pause() }
        verify(exactly = 1) { arrangement.mediaPlayer.start() }

        player.playAudio(chatB, "message-b")
        pauseA.invoke()
        resumeA.invoke()
        assertEquals(MessageIdWrapper(chatB, "message-b"), player.currentPlayingOrPausedMessage())
        verify(exactly = 0) { arrangement.mediaPlayer.pause() }
        verify(exactly = 2) { arrangement.mediaPlayer.start() }

        arrangement.focusPauses.last().invoke()
        assertEquals(MessageIdWrapper(chatB, "message-b"), player.currentPlayingOrPausedMessage())
        verify(exactly = 1) { arrangement.mediaPlayer.pause() }
        verify(exactly = 2) { arrangement.mediaPlayer.start() }
    }

    @Test
    fun givenLeaveCaptured_whenTheSameMessageStartsAgainBeforeEmit_thenTheListKeepsTheNewPlayback() = runTest(dispatcher) {
        val conversationId = ConversationId("some-dummy-value", "some.dummy.domain")
        val messageId = "same-message"
        val (arrangement, player) = playingArrangement()
        val senderName = mockk<GetSenderNameByMessageIdUseCase>()
        every { arrangement.coreLogic.getSessionScope(any()).messages.getSenderNameByMessageId } returns senderName
        coEvery { senderName(any(), any()) } returns GetSenderNameByMessageIdUseCase.Result.Success("sender")

        player.playingAudioMessageFlow.test {
            awaitItem()
            player.playAudio(conversationId, messageId)
            player.setPosition(conversationId, messageId, 5_000)
            expectMostRecentItem()
            val captured = player.leavePlayback(conversationId)
            assertNotNull(captured)
            assertEquals(true, player.stopLeaving(captured!!))
            player.playAudio(conversationId, messageId)
            player.emitLeaveStopped(captured)
            val after = expectMostRecentItem()
            val row = checkNotNull(after.listRowOrNull())
            assertEquals(messageId, row.messageId)
            assertEquals(true, row.state.isPlaying())
            assertEquals(5_000, row.state.currentPositionInMs)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private suspend fun assertLeaveClearsListPlayback(pauseBeforeStop: Boolean) {
        val conversationId = ConversationId("some-dummy-value", "some.dummy.domain")
        val messageId = "list-message"
        val (arrangement, player) = playingArrangement()
        val senderName = mockk<GetSenderNameByMessageIdUseCase>()
        every { arrangement.coreLogic.getSessionScope(any()).messages.getSenderNameByMessageId } returns senderName
        coEvery { senderName(any(), any()) } returns GetSenderNameByMessageIdUseCase.Result.Success("sender")
        if (pauseBeforeStop) every { arrangement.mediaPlayer.isPlaying } returns true

        // ConversationListViewModel.playingAudio (line 139) collects playingAudioMessageFlow.
        player.playingAudioMessageFlow.test {
            awaitItem()
            player.playAudio(conversationId, messageId)
            if (pauseBeforeStop) player.playAudio(conversationId, messageId)
            val shown = expectMostRecentItem()
            val row = checkNotNull(shown.listRowOrNull())
            assertEquals(messageId, row.messageId)
            assertEquals(pauseBeforeStop, row.state.audioMediaPlayingState is AudioMediaPlayingState.Paused)
            assertEquals(!pauseBeforeStop, row.state.isPlaying())
            assertNotNull(player.deletionObserverJobOrNull())
            val captured = player.leavePlayback(conversationId)
            assertNotNull(captured)
            player.stopIfStill(captured!!)
            val after = expectMostRecentItem()
            assertEquals(PlayingAudioMessage.None, after)
            assertNull(after.listRowOrNull())
            assertNull(player.deletionObserverJobOrNull())
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun playingArrangement(): Pair<Arrangement, ConversationAudioMessagePlayer> =
        Arrangement(tempDir)
            .withSuccessfulAssetFetch()
            .withCurrentSession()
            .withAudioMediaPlayerReturningTotalTime(1000)
            .withAudioMediaPlayerReturningParams()
            .arrange()

    private suspend fun <T> TurbineTestContext<T>.awaitAndAssertStateUpdate(assertion: (T) -> Unit) {
        val state = awaitItem()
        assert(state != null)

        assertion(state)
    }

    /** Playing or paused row, matching ConversationListViewModel.toPlayingAudioInConversation. */
    private fun PlayingAudioMessage.listRowOrNull(): PlayingAudioMessage.Some? = when {
        this is PlayingAudioMessage.Some && state.isPlaying() -> this
        this is PlayingAudioMessage.Some && state.audioMediaPlayingState is AudioMediaPlayingState.Paused -> this
        else -> null
    }

    private fun ConversationAudioMessagePlayer.deletionObserverJobOrNull(): Any? {
        val field = javaClass.getDeclaredField("deletionObserverJob")
        field.isAccessible = true
        return field.get(this)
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

    val focusPauses = mutableListOf<() -> Unit>()
    val focusResumes = mutableListOf<() -> Unit>()

    private val observedMessages = mutableMapOf<String, MutableStateFlow<ObserveMessageByIdUseCase.Result>>()

    private val testScope: CoroutineScope = CoroutineScope(dispatcher)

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
        coEvery { coreLogic.getSessionScope(any()).messages.observeMessageById(any(), any()) } answers {
            observedMessageFlow(secondArg())
        }
        every { mediaPlayer.currentPosition } returns 100

        every { servicesManager.stopPlayingAudioMessageService() } returns Unit
        every { servicesManager.startPlayingAudioMessageService() } returns Unit

        every { audioFocusHelper.setListener(any(), any()) } answers {
            focusPauses += firstArg<() -> Unit>()
            focusResumes += secondArg<() -> Unit>()
        }
        every { audioFocusHelper.abandon() } returns Unit
        every { audioFocusHelper.request() } returns true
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

    fun captureSuspendedNextAudio(
        gate: CompletableDeferred<GetNextAudioMessageInConversationUseCase.Result>
    ): Pair<GetNextAudioMessageInConversationUseCase, CapturingSlot<MediaPlayer.OnCompletionListener>> {
        val nextAudio = mockk<GetNextAudioMessageInConversationUseCase>()
        val completion = slot<MediaPlayer.OnCompletionListener>()
        every { coreLogic.getSessionScope(any()).messages.getNextAudioMessageInConversation } returns nextAudio
        coEvery { nextAudio(any(), any()) } coAnswers { gate.await() }
        verify { mediaPlayer.setOnCompletionListener(capture(completion)) }
        return nextAudio to completion
    }

    fun arrange() = this to conversationAudioMessagePlayer
}
