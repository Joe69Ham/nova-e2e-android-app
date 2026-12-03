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

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation3.runtime.NavKey
import com.wire.android.config.CoroutineTestExtension
import com.wire.android.media.audiomessage.ConversationAudioMessagePlayer
import com.wire.android.navigation.navigation3.WireNavigation3Runtime
import com.wire.android.navigation.routes.media.ConversationMediaRoute
import com.wire.android.navigation.routes.media.ImagesPreviewRoute
import com.wire.android.navigation.routes.media.MediaConversationId
import com.wire.android.navigation.routes.media.MediaGalleryRoute
import com.wire.android.navigation.routes.media.MessageDetailsRoute
import com.wire.android.navigation.runtime.WireNavigation3ProductionActions
import com.wire.android.navigation.runtime.startup.HomeRoute
import com.wire.android.navigation.runtime.wireNavigation3TabletDialogRouteTypes
import com.wire.android.ui.home.conversations.ConversationAuxId
import com.wire.android.ui.home.conversations.ConversationRoute
import com.wire.android.ui.home.conversations.ConversationRouteId
import com.wire.android.ui.home.conversations.SearchConversationMessagesRoute
import com.wire.android.ui.home.conversations.details.ConversationDetailsId
import com.wire.android.ui.home.conversations.details.GroupConversationDetailsRoute
import com.wire.android.ui.userprofile.UserProfileQualifiedId
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.navigation.WireBackStackMode
import com.wire.navigation.WireNavEntryId
import com.wire.navigation.WireNavigationCommand
import com.wire.navigation.WireNavigationController
import com.wire.navigation.WireRoute
import com.wire.navigation.WireSessionId
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

/**
 * Playback stops when the conversation entry leaves the back stack and its ViewModel store is
 * cleared. Sub-pages, rotation, screen lock and an app switch keep that entry.
 */
@ExtendWith(CoroutineTestExtension::class)
class ConversationPlaybackLeaveTest {

    private val player = mockk<ConversationAudioMessagePlayer>(relaxUnitFun = true)
    private val navigation = ConversationPlaybackStack(player)

    @Test
    fun givenConversation_whenSubPagesOpenAndClose_thenPlaybackStopsOnlyAfterTheConversationEntryIsRemoved() {
        val conversation = conversationId("conversation-a")
        navigation.openConversation(conversation)

        listOf(
            navigation.imagePreview(conversation),
            navigation.messageDetails(conversation),
            navigation.mediaGallery(conversation),
            navigation.groupDetails(conversation),
            navigation.search(conversation),
        ).forEach { subPage ->
            navigation.open(subPage)
            assertTrue(navigation.conversationEntryRemains(conversation))
            verify(exactly = 0) { player.stopPlaybackForConversation(conversation) }
            navigation.back()
            assertTrue(navigation.conversationEntryRemains(conversation))
            verify(exactly = 0) { player.stopPlaybackForConversation(conversation) }
        }

        navigation.back()

        verify(exactly = 1) { player.stopPlaybackForConversation(conversation) }
        assertFalse(navigation.conversationEntryRemains(conversation))
    }

    @Test
    fun givenGroupDetails_whenShownAsTabletDialog_thenConversationEntryStaysAndPlaybackContinues() {
        val conversation = conversationId("conversation-a")
        navigation.openConversation(conversation)
        navigation.open(navigation.groupDetails(conversation))

        assertTrue(GroupConversationDetailsRoute::class in wireNavigation3TabletDialogRouteTypes)
        assertFalse(ConversationRoute::class in wireNavigation3TabletDialogRouteTypes)
        assertEquals(
            listOf(HomeRoute.ROUTE_ID, ConversationRoute.ROUTE_ID, GroupConversationDetailsRoute.ROUTE_ID),
            navigation.routeIds(),
        )
        verify(exactly = 0) { player.stopPlaybackForConversation(conversation) }
    }

    @Test
    fun givenMediaPage_whenItsOwnViewModelIsCleared_thenConversationPlaybackContinues() {
        val conversation = conversationId("conversation-a")
        navigation.openConversation(conversation)
        navigation.open(navigation.media(conversation))
        navigation.back()

        verify(exactly = 0) { player.stopPlaybackForConversation(conversation) }
        assertTrue(navigation.conversationEntryRemains(conversation))

        navigation.back()

        verify(exactly = 1) { player.stopPlaybackForConversation(conversation) }
    }

    @Test
    fun givenConversation_whenUserGoesBackToTheList_thenPlaybackStopsOnce() {
        val conversation = conversationId("conversation-a")
        navigation.openConversation(conversation)

        navigation.leaveToConversationList()

        verify(exactly = 1) { player.stopPlaybackForConversation(conversation) }
        assertEquals(listOf(HomeRoute.ROUTE_ID), navigation.routeIds())
    }

    @Test
    fun givenConversation_whenAnotherConversationReplacesIt_thenOnlyTheLeftConversationStops() {
        val first = conversationId("conversation-a")
        val second = conversationId("conversation-b")
        navigation.openConversation(first)
        navigation.open(navigation.imagePreview(first))

        navigation.openConversation(second, WireBackStackMode.UPDATE_EXISTING)

        assertEquals(listOf(HomeRoute.ROUTE_ID, ConversationRoute.ROUTE_ID), navigation.routeIds())
        assertTrue(navigation.conversationEntryRemains(second))
        assertFalse(navigation.conversationEntryRemains(first))
        verify(exactly = 1) { player.stopPlaybackForConversation(first) }
        verify(exactly = 0) { player.stopPlaybackForConversation(second) }

        navigation.back()

        verify(exactly = 1) { player.stopPlaybackForConversation(second) }
    }

    @Test
    fun givenConversation_whenCurrentEntryIsReplaced_thenOnlyTheLeftConversationStops() {
        val first = conversationId("conversation-a")
        val second = conversationId("conversation-b")
        navigation.openConversation(first)

        navigation.openConversation(second, WireBackStackMode.REMOVE_CURRENT)

        verify(exactly = 1) { player.stopPlaybackForConversation(first) }
        verify(exactly = 0) { player.stopPlaybackForConversation(second) }
        assertTrue(navigation.conversationEntryRemains(second))
    }

    @Test
    fun givenConversation_whenEntryIsRetained_thenPlaybackContinues() {
        val conversation = conversationId("conversation-a")
        val route = navigation.openConversation(conversation)
        val viewModel = navigation.messagesViewModel(route)
        val entryIds = navigation.entryIds()

        navigation.rebindConversation()

        assertSame(viewModel, navigation.messagesViewModel(route))
        assertEquals(entryIds, navigation.entryIds())
        verify(exactly = 0) { player.stopPlaybackForConversation(conversation) }
    }

    @Test
    fun givenPlayingConversation_whenSearchHitIsChosen_thenPlaybackContinuesOnTheSameConversation() {
        val conversation = conversationId("conversation-a")
        val before = navigation.openConversation(conversation)
        navigation.open(navigation.search(conversation))

        navigation.selectSearchHit(conversation, "found-message")

        val after = navigation.conversationRoutes()
        assertEquals(1, after.size)
        assertEquals(before.conversationId, after.single().conversationId)
        assertEquals("found-message", after.single().searchedMessageId)
        assertTrue(after.single().entryId != before.entryId)
        verify(exactly = 0) { player.stopPlaybackForConversation(conversation) }
    }

    @Test
    fun givenPlayingConversation_whenProductionBackLeavesIt_thenPlaybackStops() {
        val conversation = conversationId("conversation-a")
        navigation.openConversation(conversation)
        navigation.open(navigation.search(conversation))

        navigation.leaveByProductionBack()
        navigation.leaveByProductionBack()

        verify(exactly = 1) { player.stopPlaybackForConversation(conversation) }
        assertFalse(navigation.conversationEntryRemains(conversation))
    }

    @Test
    fun givenPlayingConversation_whenProductionOpensAnotherConversation_thenOnlyTheLeftOneStops() {
        val first = conversationId("conversation-a")
        val second = conversationId("conversation-b")
        navigation.openConversation(first)

        navigation.openConversationViaProduction(second)

        verify(exactly = 1) { player.stopPlaybackForConversation(first) }
        verify(exactly = 0) { player.stopPlaybackForConversation(second) }
        assertFalse(navigation.conversationEntryRemains(first))
        assertTrue(navigation.conversationEntryRemains(second))
    }
}

class ConversationPlaybackLeaveSourceTest {

    @Test
    fun givenProductionNavigation_whenInspectingLeaveWiring_thenOnlyTheConversationEntryStopsPlayback() {
        val screen = source("app/src/main/kotlin/com/wire/android/ui/home/conversations/ConversationScreen.kt")
        val viewModel = source(
            "app/src/main/kotlin/com/wire/android/ui/home/conversations/messages/ConversationMessagesViewModel.kt"
        )
        val conversationEntry = source(
            "app/src/main/kotlin/com/wire/android/ui/home/conversations/ConversationNavigation3Entries.kt"
        )
        val mediaEntry = source(
            "app/src/main/kotlin/com/wire/android/navigation/routes/media/MediaNavigation3Entries.kt"
        )
        val host = source("core/navigation/src/main/kotlin/com/wire/android/navigation/navigation3/WireNav3Host.kt")
        val actions = source(
            "app/src/main/kotlin/com/wire/android/navigation/runtime/WireNavigation3ProductionActions.kt"
        )

        assertTrue(screen.contains("clearReplyHighlight()"))
        assertFalse(screen.contains("stopPlaybackForConversation"))
        assertFalse(screen.contains("onConversationScreenDisposed"))
        assertFalse(screen.contains("isChangingConfigurations"))
        assertTrue(viewModel.contains("override fun onCleared()"))
        assertTrue(viewModel.contains("stopPlaybackForConversation(conversationId)"))
        assertTrue(viewModel.contains("conversationStillPresent()"))
        assertTrue(viewModel.contains("bindPlaybackToConversationEntry"))
        assertTrue(conversationEntry.contains("bindPlaybackToConversationEntry"))
        assertTrue(conversationEntry.contains("conversationStillOnStack"))
        assertTrue(conversationEntry.contains("WireBackStackMode.REMOVE_CURRENT"))
        assertTrue(mediaEntry.contains("conversationMessagesViewModel("))
        assertFalse(mediaEntry.contains("bindPlaybackToConversationEntry"))
        assertTrue(host.contains("rememberViewModelStoreNavEntryDecorator"))
        assertTrue(actions.contains("WireBackStackMode.UPDATE_EXISTING"))
        assertTrue(actions.contains("WireBackStackMode.CLEAR_WHOLE"))
    }

    private fun source(path: String): String {
        val root = generateSequence(File(checkNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .first { File(it, "app/src/main/kotlin").isDirectory }
        return File(root, path).readText()
    }
}

private class ConversationPlaybackStack(
    private val player: ConversationAudioMessagePlayer,
) {
    private val sessionId = WireSessionId("session-user", "session.domain")
    private val backStack = mutableListOf<NavKey>(HomeRoute(sessionId, WireNavEntryId("home")))
    private val stores = mutableMapOf<WireNavEntryId, ViewModelStore>()
    private val arrangements = mutableMapOf<WireNavEntryId, ConversationMessagesViewModelArrangement>()
    private val viewModels = mutableMapOf<WireNavEntryId, ConversationMessagesViewModel>()
    private var entrySerial = 0

    val controller = WireNavigationController(
        backStack = backStack,
        onBackStackChanged = { previous, current, _ ->
            val surviving = current.map { it.entryId }.toSet()
            previous.filter { it.entryId !in surviving }.forEach { removed ->
                stores.remove(removed.entryId)?.clear()
                viewModels.remove(removed.entryId)
            }
            current.forEach(::install)
        },
    )

    private val productionActions = WireNavigation3ProductionActions(
        runtime = mockk<WireNavigation3Runtime>().also { runtime ->
            every { runtime.navigator } returns controller
        },
        activity = mockk(relaxed = true),
        currentSessionId = { sessionId },
        loginTypeSelector = mockk(relaxed = true),
        authenticationRouter = mockk(relaxed = true),
    )

    fun openConversation(
        conversationId: ConversationId,
        mode: WireBackStackMode = WireBackStackMode.NONE,
    ): ConversationRoute {
        val route = ConversationRoute(
            sessionId = sessionId,
            conversationId = ConversationRouteId(conversationId.value, conversationId.domain),
            entryId = WireNavEntryId("conversation-${conversationId.value}-${entrySerial++}"),
        )
        check(controller.navigate(WireNavigationCommand(destination = route, backStackMode = mode)))
        return route
    }

    fun open(route: WireRoute) {
        check(controller.navigate(WireNavigationCommand(route)))
    }

    fun back() {
        check(controller.goBack())
    }

    fun leaveToConversationList() {
        check(
            controller.navigate(
                WireNavigationCommand(
                    destination = HomeRoute(sessionId, WireNavEntryId("home-list")),
                    backStackMode = WireBackStackMode.CLEAR_WHOLE,
                )
            )
        )
    }

    fun rebindConversation() {
        controller.routes.filterIsInstance<ConversationRoute>().forEach(::install)
    }

    fun messagesViewModel(route: ConversationRoute): ConversationMessagesViewModel =
        checkNotNull(viewModels[route.entryId])

    fun routeIds(): List<String> = controller.routes.map { it.routeId }

    fun entryIds(): List<WireNavEntryId> = controller.routes.map { it.entryId }

    fun conversationEntryRemains(conversationId: ConversationId): Boolean =
        conversationStillOnStack(conversationId, controller.routes)

    fun conversationRoutes(): List<ConversationRoute> = controller.routes.filterIsInstance<ConversationRoute>()

    fun selectSearchHit(conversationId: ConversationId, messageId: String) {
        productionActions.openConversationAtMessage(
            ConversationAuxId(conversationId.value, conversationId.domain),
            messageId,
        )
    }

    fun leaveByProductionBack() {
        productionActions.exitConversation()
    }

    fun openConversationViaProduction(conversationId: ConversationId) {
        productionActions.openConversation(
            UserProfileQualifiedId(conversationId.value, conversationId.domain),
        )
    }

    fun imagePreview(conversationId: ConversationId) = ImagesPreviewRoute(
        sessionId = sessionId,
        conversationId = conversationId.toMediaId(),
        conversationName = "Conversation",
        assetUris = emptyList(),
    )

    fun messageDetails(conversationId: ConversationId) = MessageDetailsRoute(
        sessionId = sessionId,
        conversationId = conversationId.toMediaId(),
        messageId = "message",
        isSelfMessage = false,
    )

    fun mediaGallery(conversationId: ConversationId) = MediaGalleryRoute(
        sessionId = sessionId,
        conversationId = conversationId.toMediaId(),
        messageId = "message",
        isSelfAsset = false,
        isEphemeral = false,
        messageOptionsEnabled = true,
    )

    fun groupDetails(conversationId: ConversationId) = GroupConversationDetailsRoute(
        sessionId = sessionId,
        conversationId = ConversationDetailsId(conversationId.value, conversationId.domain),
    )

    fun search(conversationId: ConversationId) = SearchConversationMessagesRoute(
        sessionId = sessionId,
        conversationId = ConversationAuxId(conversationId.value, conversationId.domain),
    )

    fun media(conversationId: ConversationId) = ConversationMediaRoute(
        sessionId = sessionId,
        conversationId = conversationId.toMediaId(),
    )

    private fun install(route: WireRoute) {
        when (route) {
            is ConversationRoute -> viewModelFor(
                entryId = route.entryId,
                conversationId = ConversationId(route.conversationId.value, route.conversationId.domain),
                bindToEntry = true,
            )
            is ConversationMediaRoute -> viewModelFor(
                entryId = route.entryId,
                conversationId = ConversationId(route.conversationId.value, route.conversationId.domain),
                bindToEntry = false,
            )
            else -> Unit
        }
    }

    private fun viewModelFor(
        entryId: WireNavEntryId,
        conversationId: ConversationId,
        bindToEntry: Boolean,
    ): ConversationMessagesViewModel {
        val arrangement = arrangements.getOrPut(entryId) {
            ConversationMessagesViewModelArrangement(conversationId)
                .useAudioPlayer(player)
                .withSuccessfulViewModelInit()
        }
        val store = stores.getOrPut(entryId) { ViewModelStore() }
        val factory = viewModelFactory { initializer { arrangement.arrange().second } }
        val viewModel = ViewModelProvider.create(store, factory)[ConversationMessagesViewModel::class]
        if (bindToEntry) {
            viewModel.bindPlaybackToConversationEntry {
                conversationStillOnStack(conversationId, controller.routes)
            }
        }
        viewModels[entryId] = viewModel
        return viewModel
    }

    private fun ConversationId.toMediaId() = MediaConversationId(value, domain)
}

private fun conversationId(value: String) = ConversationId(value, "conversation.domain")
