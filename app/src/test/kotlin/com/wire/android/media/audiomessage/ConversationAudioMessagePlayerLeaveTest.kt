/*
 * Wire
 * Copyright (C) 2026 Wire Swiss GmbH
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

import android.media.MediaPlayer
import com.wire.kalium.common.error.NetworkFailure
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.asset.MessageAssetResult
import com.wire.kalium.logic.feature.message.GetNextAudioMessageInConversationUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toOkioPath
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Leaving a chat stops its voice message. Every late callback (asset, completion, focus, notification)
 * that belongs to the stopped playback must not touch the player afterwards.
 */
class ConversationAudioMessagePlayerLeaveTest {

    @TempDir
    lateinit var tempDir: File

    private val account = UserId("some-user-value", "some.user.domain")
    private val chatA = ConversationId("chat-a", "some.dummy.domain")
    private val chatB = ConversationId("chat-b", "some.dummy.domain")

    private fun assetSuccess(): MessageAssetResult.Success {
        val file = File(tempDir, "asset").apply { createNewFile() }
        return MessageAssetResult.Success(decodedAssetPath = file.toOkioPath(), assetSize = 0, assetName = "asset")
    }

    @Test
    fun givenPlayingMessage_whenItsChatIsLeft_thenPlaybackServiceAndFocusStop() = runTest(UnconfinedTestDispatcher()) {
        val (arrangement, player) = Arrangement(tempDir).withSuccessfulAssetFetch().withCurrentSession()
            .withAudioMediaPlayerReturningTotalTime(1000).arrange()

        val shown = mutableListOf<PlayingAudioMessage>()
        val display = launch { player.playingAudioMessageFlow.collect { shown += it } }

        player.playAudio(chatA, "a1")
        assert(shown.last() is PlayingAudioMessage.Some)
        player.onChatLeft(account, chatA)
        display.cancel()

        with(arrangement) {
            verify(exactly = 2) { mediaPlayer.reset() } // before playing, and the stop
            verify(exactly = 1) { servicesManager.stopPlayingAudioMessageService() }
            verify(exactly = 1) { audioFocusHelper.abandon() }
        }
        assertEquals(PlayingAudioMessage.None, shown.last())
    }

    @Test
    fun givenAutoplayOfNextMessageFails_thenServiceAndFocusAreReleased() = runTest(UnconfinedTestDispatcher()) {
        val (arrangement, player) = Arrangement(tempDir).withSuccessfulAssetFetch().withCurrentSession()
            .withAudioMediaPlayerReturningTotalTime(1000).arrange()
        val completion = slot<MediaPlayer.OnCompletionListener>()
        verify { arrangement.mediaPlayer.setOnCompletionListener(capture(completion)) }
        coEvery {
            arrangement.coreLogic.getSessionScope(any()).messages.getNextAudioMessageInConversation(any(), any())
        } returns GetNextAudioMessageInConversationUseCase.Result.Success("a2", "")
        coEvery { arrangement.getAssetMessage.invoke(chatA, "a2") } returns CompletableDeferred(
            MessageAssetResult.Failure(NetworkFailure.NoNetworkConnection(null), false)
        )

        player.playAudio(chatA, "a1")
        completion.captured.onCompletion(arrangement.mediaPlayer)

        verify(exactly = 1) { arrangement.mediaPlayer.start() }
        verify(exactly = 1) { arrangement.servicesManager.stopPlayingAudioMessageService() }
        verify(exactly = 1) { arrangement.audioFocusHelper.abandon() }
    }

    @Test
    fun givenNobodyWatching_whenTheChatIsLeft_thenTheNextDisplayStartsWithNothingPlaying() = runTest(UnconfinedTestDispatcher()) {
        val (_, player) = Arrangement(tempDir).withSuccessfulAssetFetch().withCurrentSession()
            .withAudioMediaPlayerReturningTotalTime(1000).arrange()
        val chatScreenSaw = mutableListOf<PlayingAudioMessage>()
        val chatScreen = launch { player.playingAudioMessageFlow.collect { chatScreenSaw += it } }
        player.playAudio(chatA, "a1")
        chatScreen.cancel() // the chat screen stops collecting when it is left
        assert(chatScreenSaw.last() is PlayingAudioMessage.Some) // the flow held a playing message before the leave

        player.onChatLeft(account, chatA)
        val chatList = mutableListOf<PlayingAudioMessage>()
        val list = launch { player.playingAudioMessageFlow.collect { chatList += it } }
        list.cancel()

        assert(chatList.isNotEmpty() && chatList.first() is PlayingAudioMessage.None)
        assert(chatList.none { it is PlayingAudioMessage.Some })
    }

    @Test
    fun givenServicePostsGenericNotification_whenTheChatIsLeftMeanwhile_thenTheStopComesAfterThePost() =
        runTest(UnconfinedTestDispatcher()) {
            val (arrangement, player) = Arrangement(tempDir).withSuccessfulAssetFetch().withCurrentSession()
                .withAudioMediaPlayerReturningTotalTime(1000).arrange()
            val events = mutableListOf<String>()
            every { arrangement.servicesManager.stopPlayingAudioMessageService() } answers { events += "stop" }
            player.playAudio(chatA, "a1")

            // the leave arrives while the service is deciding: it must wait until the notification is posted
            val wasIdle = player.runIfIdleElse(idle = { events += "self-stop" }) {
                player.onChatLeft(account, chatA)
                events += "post"
            }

            assert(!wasIdle)
            assert(events == listOf("post", "stop")) { "events: $events" }
            // the next decision sees the left chat and lets the service stop itself
            assert(player.runIfIdleElse(idle = { events += "self-stop" }, busy = { events += "post" }))
            assert(events == listOf("post", "stop", "self-stop")) { "events: $events" }
        }

    @Test
    fun givenPlayingMessage_whenAnotherChatIsLeft_thenKeepPlaying() = runTest(UnconfinedTestDispatcher()) {
        val (arrangement, player) = Arrangement(tempDir).withSuccessfulAssetFetch().withCurrentSession()
            .withAudioMediaPlayerReturningTotalTime(1000).arrange()

        player.playAudio(chatA, "a1")
        player.onChatLeft(account, chatB)
        player.onChatLeft(UserId("other-account", "some.user.domain"), chatA)

        with(arrangement) {
            verify(exactly = 1) { mediaPlayer.reset() }
            verify(exactly = 0) { servicesManager.stopPlayingAudioMessageService() }
        }
    }

    @Test
    fun givenMessageStillFetching_whenItsChatIsLeft_thenTheFetchedAudioNeverStarts() = runTest(UnconfinedTestDispatcher()) {
        val (arrangement, player) = Arrangement(tempDir).withCurrentSession().arrange()
        val asset = CompletableDeferred<MessageAssetResult>()
        coEvery { arrangement.getAssetMessage.invoke(any<ConversationId>(), any<String>()) } returns asset

        val play = launch { player.playAudio(chatA, "a1") }
        player.onChatLeft(account, chatA)
        asset.complete(assetSuccess())
        play.join()

        with(arrangement) {
            verify(exactly = 0) { mediaPlayer.start() }
            verify(exactly = 0) { mediaPlayer.setDataSource(any(), any()) }
            verify(exactly = 0) { servicesManager.startPlayingAudioMessageService() }
        }
    }

    @Test
    fun givenNewMessageInOtherChatFetching_whenThePreviousChatLeaveArrivesLate_thenTheNewMessageStillStarts() =
        runTest(UnconfinedTestDispatcher()) {
            val (arrangement, player) = Arrangement(tempDir).withSuccessfulAssetFetch().withCurrentSession()
                .withAudioMediaPlayerReturningTotalTime(1000).arrange()
            player.playAudio(chatA, "a1")

            val asset = CompletableDeferred<MessageAssetResult>()
            coEvery { arrangement.getAssetMessage.invoke(chatB, "b1") } returns asset
            val play = launch { player.playAudio(chatB, "b1") }
            player.onChatLeft(account, chatA)
            asset.complete(assetSuccess())
            play.join()

            verify(exactly = 2) { arrangement.mediaPlayer.start() }
            verify(exactly = 0) { arrangement.servicesManager.stopPlayingAudioMessageService() }
        }

    @Test
    fun givenPausedMessage_whenChatIsLeftAndNotificationResumes_thenPlayerIsNotStartedAgain() = runTest(UnconfinedTestDispatcher()) {
        val (arrangement, player) = Arrangement(tempDir).withSuccessfulAssetFetch().withCurrentSession()
            .withAudioMediaPlayerReturningTotalTime(1000).arrange()

        player.playAudio(chatA, "a1")
        every { arrangement.mediaPlayer.isPlaying } returns true
        player.resumeOrPauseCurrentAudioMessage() // pause
        every { arrangement.mediaPlayer.isPlaying } returns false
        player.onChatLeft(account, chatA)
        player.resumeOrPauseCurrentAudioMessage() // late tap on the notification

        verify(exactly = 1) { arrangement.mediaPlayer.start() }
        verify(exactly = 1) { arrangement.mediaPlayer.pause() }
    }

    @Test
    fun givenFocusCallbacksOfStoppedPlayback_whenTheyArriveLate_thenPlayerIsUntouched() = runTest(UnconfinedTestDispatcher()) {
        val (arrangement, player) = Arrangement(tempDir).withSuccessfulAssetFetch().withCurrentSession()
            .withAudioMediaPlayerReturningTotalTime(1000).arrange()
        val onPause = slot<() -> Unit>()
        val onResume = slot<() -> Unit>()
        verify { arrangement.audioFocusHelper.setListener(capture(onPause), capture(onResume)) }

        player.playAudio(chatA, "a1")
        player.onChatLeft(account, chatA)
        every { arrangement.mediaPlayer.isPlaying } returns true
        onPause.captured()
        onResume.captured()

        verify(exactly = 1) { arrangement.mediaPlayer.start() }
        verify(exactly = 0) { arrangement.mediaPlayer.pause() }
    }

    @Test
    fun givenFocusLostAndRegained_whilePlaying_thenPauseAndResume() = runTest(UnconfinedTestDispatcher()) {
        val (arrangement, player) = Arrangement(tempDir).withSuccessfulAssetFetch().withCurrentSession()
            .withAudioMediaPlayerReturningTotalTime(1000).arrange()
        val onPause = slot<() -> Unit>()
        val onResume = slot<() -> Unit>()
        verify { arrangement.audioFocusHelper.setListener(capture(onPause), capture(onResume)) }
        // no state collector: resuming must not depend on the pause having reached the state history

        player.playAudio(chatA, "a1")
        every { arrangement.mediaPlayer.isPlaying } returns true
        onPause.captured()
        every { arrangement.mediaPlayer.isPlaying } returns false
        onResume.captured()

        verify(exactly = 1) { arrangement.mediaPlayer.pause() }
        verify(exactly = 2) { arrangement.mediaPlayer.start() }
    }

    @Test
    fun givenUserPausedAfterFocusLoss_whenFocusComesBack_thenStayPaused() = runTest(UnconfinedTestDispatcher()) {
        val (arrangement, player) = Arrangement(tempDir).withSuccessfulAssetFetch().withCurrentSession()
            .withAudioMediaPlayerReturningTotalTime(1000).arrange()
        val onPause = slot<() -> Unit>()
        val onResume = slot<() -> Unit>()
        verify { arrangement.audioFocusHelper.setListener(capture(onPause), capture(onResume)) }

        player.playAudio(chatA, "a1")
        every { arrangement.mediaPlayer.isPlaying } returns true
        player.resumeOrPauseCurrentAudioMessage() // the user pauses
        every { arrangement.mediaPlayer.isPlaying } returns false
        onResume.captured()

        verify(exactly = 1) { arrangement.mediaPlayer.start() }
    }

    @Test
    fun givenCompletionOfStoppedPlayback_whenItArrivesLate_thenNoAutoplay() = runTest(UnconfinedTestDispatcher()) {
        val (arrangement, player) = Arrangement(tempDir).withSuccessfulAssetFetch().withCurrentSession()
            .withAudioMediaPlayerReturningTotalTime(1000).arrange()
        val completion = slot<MediaPlayer.OnCompletionListener>()
        verify { arrangement.mediaPlayer.setOnCompletionListener(capture(completion)) }
        coEvery {
            arrangement.coreLogic.getSessionScope(any()).messages.getNextAudioMessageInConversation(any(), any())
        } returns GetNextAudioMessageInConversationUseCase.Result.Success("a2", "")

        player.playAudio(chatA, "a1")
        player.onChatLeft(account, chatA)
        completion.captured.onCompletion(arrangement.mediaPlayer)

        verify(exactly = 1) { arrangement.mediaPlayer.start() }
        coVerify(exactly = 0) { arrangement.getAssetMessage.invoke(chatA, "a2") }
    }

    @Test
    fun givenAutoplayOfNextMessageFetching_whenChatIsLeft_thenNextMessageNeverStarts() = runTest(UnconfinedTestDispatcher()) {
        val (arrangement, player) = Arrangement(tempDir).withSuccessfulAssetFetch().withCurrentSession()
            .withAudioMediaPlayerReturningTotalTime(1000).arrange()
        val completion = slot<MediaPlayer.OnCompletionListener>()
        verify { arrangement.mediaPlayer.setOnCompletionListener(capture(completion)) }
        coEvery {
            arrangement.coreLogic.getSessionScope(any()).messages.getNextAudioMessageInConversation(any(), any())
        } returns GetNextAudioMessageInConversationUseCase.Result.Success("a2", "")
        val nextAsset = CompletableDeferred<MessageAssetResult>()
        coEvery { arrangement.getAssetMessage.invoke(chatA, "a2") } returns nextAsset

        player.playAudio(chatA, "a1")
        completion.captured.onCompletion(arrangement.mediaPlayer) // autoplay requests a2, which is still fetching
        player.onChatLeft(account, chatA)
        nextAsset.complete(assetSuccess())

        verify(exactly = 1) { arrangement.mediaPlayer.start() }
        verify(exactly = 1) { arrangement.servicesManager.stopPlayingAudioMessageService() }
    }

    @Test
    fun givenAutoplay_whenChatStaysOpen_thenNextMessageStarts() = runTest(UnconfinedTestDispatcher()) {
        val (arrangement, player) = Arrangement(tempDir).withSuccessfulAssetFetch().withCurrentSession()
            .withAudioMediaPlayerReturningTotalTime(1000).arrange()
        val completion = slot<MediaPlayer.OnCompletionListener>()
        verify { arrangement.mediaPlayer.setOnCompletionListener(capture(completion)) }
        coEvery {
            arrangement.coreLogic.getSessionScope(any()).messages.getNextAudioMessageInConversation(any(), any())
        } returns GetNextAudioMessageInConversationUseCase.Result.Success("a2", "")

        player.playAudio(chatA, "a1")
        completion.captured.onCompletion(arrangement.mediaPlayer)

        verify(exactly = 2) { arrangement.mediaPlayer.start() }
        coVerify(exactly = 1) { arrangement.getAssetMessage.invoke(chatA, "a2") }
    }

    @Test
    fun givenAppTaskRemoved_whenStopAll_thenPlaybackStops() = runTest(UnconfinedTestDispatcher()) {
        val (arrangement, player) = Arrangement(tempDir).withSuccessfulAssetFetch().withCurrentSession()
            .withAudioMediaPlayerReturningTotalTime(1000).arrange()

        player.playAudio(chatA, "a1")
        player.stopAll()

        verify(exactly = 1) { arrangement.servicesManager.stopPlayingAudioMessageService() }
        verify(exactly = 1) { arrangement.audioFocusHelper.abandon() }
    }
}
