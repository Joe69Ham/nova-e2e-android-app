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
import com.wire.navigation.WireBackStackMode
import com.wire.navigation.WireNavigationCommand
import com.wire.navigation.WireNavigationController
import com.wire.navigation.WireRoute
import com.wire.navigation.WireSessionId
import io.mockk.coVerify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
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
        assertFalse(openChat.routes.contains(chatConversationId))

        val (arrangement, viewModel) = chatViewModel(openChat.routes)
            .withPlayingOrPausedMessage()
            .arrange()
        viewModel.onNavigationEntryCleared()

        coVerify(exactly = 1) { arrangement.conversationAudioMessagePlayer.forceToStopCurrentAudioMessage() }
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
            assertFalse(openChat.routes.contains(chatConversationId))

            val (arrangement, viewModel) = chatViewModel(openChat.routes)
                .withPlayingOrPausedMessage()
                .arrange()
            viewModel.onNavigationEntryCleared()

            coVerify(exactly = 1) { arrangement.conversationAudioMessagePlayer.forceToStopCurrentAudioMessage() }
        }

    @Test
    fun givenAudioOfAnotherConversation_whenThisChatIsLeft_thenPlaybackIsNotStopped() = runTest {
        val openChat = openChat()
        assertTrue(openChat.controller.goBack())
        assertFalse(openChat.routes.contains(chatConversationId))

        val (arrangement, viewModel) = chatViewModel(openChat.routes)
            .withPlayingOrPausedMessageIn(ConversationId("other", "wire.test"))
            .arrange()
        viewModel.onNavigationEntryCleared()

        coVerify(exactly = 0) { arrangement.conversationAudioMessagePlayer.forceToStopCurrentAudioMessage() }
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

        assertFalse(openChat.controller.routes.any { it.entryId == openChat.conversation.entryId })
        assertTrue(openChat.routes.contains(chatConversationId))
        val (arrangement, viewModel) = chatViewModel(openChat.routes)
            .withPlayingOrPausedMessage()
            .arrange()
        viewModel.onNavigationEntryCleared()

        coVerify(exactly = 0) { arrangement.conversationAudioMessagePlayer.forceToStopCurrentAudioMessage() }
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
            assertTrue(openChat.controller.routes.any { it.entryId == openChat.conversation.entryId })
            assertTrue(openChat.controller.goBack())
            assertTrue(openChat.controller.routes.any { it.entryId == openChat.conversation.entryId })
        }

        assertTrue(openChat.routes.contains(chatConversationId))
        val (arrangement, viewModel) = chatViewModel(openChat.routes)
            .withPlayingOrPausedMessage()
            .arrange()
        viewModel.onNavigationEntryCleared()

        coVerify(exactly = 0) { arrangement.conversationAudioMessagePlayer.forceToStopCurrentAudioMessage() }
    }

    @Test
    fun givenMediaRouteViewModel_whenItsEntryIsCleared_thenItDoesNotStopPlayback() = runTest {
        val openChat = openChat()
        assertTrue(openChat.controller.goBack())
        assertFalse(openChat.routes.contains(chatConversationId))

        val (arrangement, viewModel) = chatViewModel(openChat.routes)
            .withStopsAudioOnLeave(false)
            .withPlayingOrPausedMessage()
            .arrange()
        viewModel.onNavigationEntryCleared()

        coVerify(exactly = 0) { arrangement.conversationAudioMessagePlayer.forceToStopCurrentAudioMessage() }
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
        val routes = OpenConversationRoutes().also { it.attach(backStack) }
        return OpenChat(routes, WireNavigationController(backStack), conversation, session)
    }

    private data class OpenChat(
        val routes: OpenConversationRoutes,
        val controller: WireNavigationController,
        val conversation: ConversationRoute,
        val session: WireSessionId,
    )
}

private val chatConversationId = ConversationId("some-dummy-value", "some.dummy.domain")

private fun ViewModel.onNavigationEntryCleared() {
    viewModelScope.cancel()
    val onCleared = ViewModel::class.java.getDeclaredMethod("onCleared")
    onCleared.isAccessible = true
    onCleared.invoke(this)
}
