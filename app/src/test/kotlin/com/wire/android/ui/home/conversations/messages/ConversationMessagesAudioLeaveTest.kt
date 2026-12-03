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
package com.wire.android.ui.home.conversations.messages

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation3.runtime.NavKey
import com.wire.android.config.CoroutineTestExtension
import com.wire.android.media.audiomessage.ConversationAudioMessagePlayer.LeavePlayback
import com.wire.android.navigation.OpenConversationRoutes
import com.wire.android.navigation.routes.media.ConversationMediaRoute
import com.wire.android.navigation.routes.media.ImagesPreviewRoute
import com.wire.android.navigation.routes.media.MediaConversationId
import com.wire.android.navigation.routes.media.MessageDetailsRoute
import com.wire.android.navigation.runtime.startup.HomeRoute
import com.wire.android.ui.home.conversations.ConversationAuxId
import com.wire.android.ui.home.conversations.ConversationRoute
import com.wire.android.ui.home.conversations.ConversationRouteId
import com.wire.android.ui.home.conversations.SearchConversationMessagesRoute
import com.wire.android.ui.home.conversations.details.ConversationDetailsId
import com.wire.android.ui.home.conversations.details.GroupConversationDetailsRoute
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.user.UserId
import com.wire.navigation.WireBackStackMode
import com.wire.navigation.WireNavigationCommand
import com.wire.navigation.WireNavigationController
import com.wire.navigation.WireRoute
import com.wire.navigation.WireSessionId
import io.mockk.coVerify
import io.mockk.every
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@OptIn(ExperimentalCoroutinesApi::class)
@ExtendWith(CoroutineTestExtension::class)
class ConversationMessagesAudioLeaveTest {

    @Test
    fun givenPlayingOrPausedMessage_whenBackLeavesTheChat_thenStopUsesTheNotificationStopPath() = runTest {
        val openChat = openChat()
        assertTrue(openChat.controller.goBack())
        openChat.publish()
        assertFalse(openChat.contains(chatConversationId))

        val (arrangement, viewModel) = chatViewModel(openChat.routes)
            .withPlayingOrPausedMessage()
            .arrange()
        viewModel.onNavigationEntryCleared()

        verify(exactly = 1) { arrangement.conversationAudioMessagePlayer.cancelOrderedPlayback(chatConversationId) }
        verify(exactly = 1) { arrangement.conversationAudioMessagePlayer.stopLeaving(any()) }
    }

    @Test
    fun givenPlayingOrPausedMessage_whenAnotherConversationReplacesTheChat_thenStopUsesTheNotificationStopPath() =
        runTest {
            val openChat = openChat()
            // Same mode as WireNavigation3ProductionActions.openConversation.
            openChat.controller.navigate(
                WireNavigationCommand(
                    ConversationRoute(openChat.session, ConversationRouteId("other", "wire.test")),
                    WireBackStackMode.UPDATE_EXISTING,
                )
            )
            openChat.publish()
            assertFalse(openChat.contains(chatConversationId))

            val (arrangement, viewModel) = chatViewModel(openChat.routes)
                .withPlayingOrPausedMessage()
                .arrange()
            viewModel.onNavigationEntryCleared()

            verify(exactly = 1) { arrangement.conversationAudioMessagePlayer.stopLeaving(any()) }
        }

    @Test
    fun givenAudioOfAnotherConversation_whenThisChatIsLeft_thenPlaybackIsNotStopped() = runTest {
        val openChat = openChat()
        assertTrue(openChat.controller.goBack())
        openChat.publish()
        assertFalse(openChat.contains(chatConversationId))

        val (arrangement, viewModel) = chatViewModel(openChat.routes)
            .withPlayingOrPausedMessageIn(ConversationId("other", "wire.test"))
            .arrange()
        viewModel.onNavigationEntryCleared()

        verify(exactly = 0) { arrangement.conversationAudioMessagePlayer.stopLeaving(any()) }
    }

    @Test
    fun givenSearchHitReplacesTheSameChat_whenOldEntryIsCleared_thenPlaybackContinues() = runTest {
        val openChat = openChat()
        val conversationId = openChat.conversation.conversationId
        openChat.controller.navigate(
            WireNavigationCommand(
                SearchConversationMessagesRoute(
                    openChat.session,
                    ConversationAuxId(conversationId.value, conversationId.domain),
                )
            )
        )
        // Same command as WireNavigation3ProductionActions.openConversationAtMessage.
        openChat.controller.navigate(
            WireNavigationCommand(
                ConversationRoute(
                    openChat.session,
                    conversationId,
                    searchedMessageId = "search-hit",
                ),
                WireBackStackMode.UPDATE_EXISTING,
            )
        )

        openChat.publish()
        assertFalse(openChat.controller.routes.any { it.entryId == openChat.conversation.entryId })
        assertTrue(openChat.contains(chatConversationId))
        val (arrangement, viewModel) = chatViewModel(openChat.routes)
            .withPlayingOrPausedMessage()
            .arrange()
        viewModel.onNavigationEntryCleared()

        verify(exactly = 0) { arrangement.conversationAudioMessagePlayer.stopLeaving(any()) }
    }

    @Test
    fun givenChatSubpage_whenChatEntryStays_thenClearingDoesNotStop() = runTest {
        val openChat = openChat()
        val mediaId = MediaConversationId(
            openChat.conversation.conversationId.value,
            openChat.conversation.conversationId.domain,
        )
        val subpages = listOf<WireRoute>(
            ImagesPreviewRoute(openChat.session, mediaId, "chat", emptyList()),
            MessageDetailsRoute(openChat.session, mediaId, "message", false),
            GroupConversationDetailsRoute(
                openChat.session,
                ConversationDetailsId(mediaId.value, mediaId.domain),
            ),
            SearchConversationMessagesRoute(
                openChat.session,
                ConversationAuxId(mediaId.value, mediaId.domain),
            ),
            ConversationMediaRoute(openChat.session, mediaId),
        )

        subpages.forEach { subpage ->
            openChat.controller.navigate(WireNavigationCommand(subpage))
            openChat.publish()
            assertTrue(openChat.controller.routes.any { it.entryId == openChat.conversation.entryId })
            assertTrue(openChat.contains(chatConversationId))
            val (arrangement, viewModel) = chatViewModel(openChat.routes)
                .withPlayingOrPausedMessage()
                .arrange()
            viewModel.onNavigationEntryCleared()
            verify(exactly = 0) { arrangement.conversationAudioMessagePlayer.stopLeaving(any()) }
            assertTrue(openChat.controller.goBack())
            openChat.publish()
            assertTrue(openChat.controller.routes.any { it.entryId == openChat.conversation.entryId })
        }
    }

    @Test
    fun givenMediaRouteViewModel_whenItsEntryIsCleared_thenItDoesNotStopPlayback() = runTest {
        val openChat = openChat()
        assertTrue(openChat.controller.goBack())
        openChat.publish()
        assertFalse(openChat.contains(chatConversationId))

        val (arrangement, viewModel) = chatViewModel(openChat.routes)
            .withStopsAudioOnLeave(false)
            .withPlayingOrPausedMessage()
            .arrange()
        viewModel.onNavigationEntryCleared()

        verify(exactly = 0) { arrangement.conversationAudioMessagePlayer.stopLeaving(any()) }
    }

    @Test
    fun givenLeaveCaptured_whenCleared_thenTheStopAppliesBeforeTheScopeRuns() = runTest {
        val openChat = openChat()
        assertTrue(openChat.controller.goBack())
        openChat.publish()
        val captured = LeavePlayback(chatConversationId, "audio-message", generation = 1)
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val (arrangement, viewModel) = chatViewModel(openChat.routes)
            .withApplicationScope(scope)
            .withLeavePlayback(captured)
            .arrange()

        viewModel.onNavigationEntryCleared()
        verify(exactly = 1) { arrangement.conversationAudioMessagePlayer.stopLeaving(captured) }
        coVerify(exactly = 0) { arrangement.conversationAudioMessagePlayer.emitLeaveStopped(any()) }

        every { arrangement.conversationAudioMessagePlayer.leavePlayback(any()) } returns
            LeavePlayback(chatConversationId, "audio-message", generation = 2)
        advanceUntilIdle()

        coVerify(exactly = 1) { arrangement.conversationAudioMessagePlayer.emitLeaveStopped(captured) }
        verify(exactly = 1) { arrangement.conversationAudioMessagePlayer.stopLeaving(any()) }
    }

    @Test
    fun givenSameConversationUnderAnotherAccount_whenThisAccountIsCleared_thenPlaybackStops() = runTest {
        val openChat = openChat()
        val otherAccount = WireSessionId("other-user", "wire.test")
        openChat.controller.replaceBackStack(
            listOf(
                HomeRoute(otherAccount),
                ConversationRoute(
                    otherAccount,
                    ConversationRouteId(chatConversationId.value, chatConversationId.domain),
                ),
            )
        )
        openChat.publish()
        assertFalse(openChat.contains(chatConversationId))
        assertTrue(
            openChat.routes.contains(
                UserId(otherAccount.value, otherAccount.domain),
                chatConversationId,
            )
        )

        val (arrangement, viewModel) = chatViewModel(openChat.routes)
            .withPlayingOrPausedMessage()
            .arrange()
        viewModel.onNavigationEntryCleared()

        verify(exactly = 1) { arrangement.conversationAudioMessagePlayer.stopLeaving(any()) }
    }

    @Test
    fun givenTwoHosts_whenTheSecondAttaches_thenItDoesNotReplaceOrClearTheOwner() {
        val routes = OpenConversationRoutes()
        val first = Any()
        val second = Any()
        val session = WireSessionId("user", "wire.test")
        val conversation = ConversationRoute(
            session,
            ConversationRouteId("chat", "wire.test"),
            pendingText = "draft",
        )
        val stack = mutableListOf<NavKey>(conversation)
        routes.attach(first, stack)
        stack.clear()

        val account = UserId(session.value, session.domain)
        val conversationId = ConversationId("chat", "wire.test")
        assertTrue(routes.contains(account, conversationId))
        routes.attach(second, emptyList())
        routes.detach(second)
        assertTrue(routes.contains(account, conversationId))
        routes.detach(first)
        assertFalse(routes.contains(account, conversationId))
        assertFalse(routes.closed(account, conversationId))
    }

    @Test
    fun givenHostDetachedWhileChatWasOpen_whenEntryIsCleared_thenPlaybackContinues() = runTest {
        val openChat = openChat()
        val account = UserId(openChat.session.value, openChat.session.domain)
        assertTrue(openChat.contains(chatConversationId))
        openChat.routes.detach(openChat.host)
        assertFalse(openChat.contains(chatConversationId))
        assertFalse(openChat.routes.closed(account, chatConversationId))

        val (arrangement, viewModel) = chatViewModel(openChat.routes)
            .withPlayingOrPausedMessage()
            .arrange()
        viewModel.onNavigationEntryCleared()

        verify(exactly = 0) { arrangement.conversationAudioMessagePlayer.cancelOrderedPlayback(any()) }
        verify(exactly = 0) { arrangement.conversationAudioMessagePlayer.stopLeaving(any()) }
    }

    @Test
    fun givenNoCapturablePlayback_whenTheChatIsLeft_thenTheOrderedPlayIsCancelled() = runTest {
        val openChat = openChat()
        assertTrue(openChat.controller.goBack())
        openChat.publish()
        assertFalse(openChat.contains(chatConversationId))
        assertTrue(openChat.routes.closed(UserId(openChat.session.value, openChat.session.domain), chatConversationId))

        val (arrangement, viewModel) = chatViewModel(openChat.routes).arrange()
        viewModel.onNavigationEntryCleared()

        verify(exactly = 1) { arrangement.conversationAudioMessagePlayer.cancelOrderedPlayback(chatConversationId) }
        verify(exactly = 0) { arrangement.conversationAudioMessagePlayer.stopLeaving(any()) }
    }

    private fun chatViewModel(routes: OpenConversationRoutes) =
        ConversationMessagesViewModelArrangement()
            .withSuccessfulViewModelInit()
            .withOpenConversationRoutes(routes)

    private fun openChat(): OpenChat {
        val session = WireSessionId("user", "wire.test")
        val conversation = ConversationRoute(
            session,
            ConversationRouteId(chatConversationId.value, chatConversationId.domain),
        )
        val backStack = mutableListOf<NavKey>(HomeRoute(session), conversation)
        val chat = OpenChat(
            OpenConversationRoutes(),
            WireNavigationController(backStack),
            conversation,
            session,
            host = Any(),
        )
        chat.publish()
        return chat
    }

    private data class OpenChat(
        val routes: OpenConversationRoutes,
        val controller: WireNavigationController,
        val conversation: ConversationRoute,
        val session: WireSessionId,
        val host: Any,
    ) {
        fun publish() = routes.attach(host, controller.routes)

        fun contains(conversationId: ConversationId) =
            routes.contains(UserId(session.value, session.domain), conversationId)
    }
}

private val chatConversationId = ConversationId("some-dummy-value", "some.dummy.domain")

private fun ViewModel.onNavigationEntryCleared() {
    viewModelScope.cancel()
    val onCleared = ViewModel::class.java.getDeclaredMethod("onCleared")
    onCleared.isAccessible = true
    onCleared.invoke(this)
}
