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
package com.wire.android.navigation

import com.wire.android.feature.cells.navigation.CellsFilesArguments
import com.wire.android.feature.cells.navigation.ConversationFilesRoute
import com.wire.android.media.audiomessage.ConversationAudioMessagePlayer
import com.wire.android.navigation.routes.media.AuthenticatedImportMediaRoute
import com.wire.android.navigation.routes.media.ConversationMediaRoute
import com.wire.android.navigation.routes.media.MediaConversationId
import com.wire.android.ui.home.conversations.ConversationAuxId
import com.wire.android.ui.home.conversations.ConversationRoute
import com.wire.android.ui.home.conversations.ConversationRouteId
import com.wire.android.ui.home.conversations.SearchConversationMessagesRoute
import com.wire.android.ui.userprofile.UserProfileQualifiedId
import com.wire.android.ui.userprofile.other.OtherUserProfileRoute
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.user.UserId
import com.wire.navigation.WireNavEntryId
import com.wire.navigation.WireSessionId
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test

class ChatPlaybackLeaveTest {

    private val session = WireSessionId("user", "wire.example")
    private val account = UserId("user", "wire.example")
    private val chatA = ConversationId("chat-a", "wire.example")
    private val player = mockk<ConversationAudioMessagePlayer>(relaxed = true)
    private val leave = ChatPlaybackLeave(player)
    private val host1 = PlaybackHost("host-1", taskId = 1)
    private val host2 = PlaybackHost("host-2", taskId = 2)

    private fun routeA(entry: String = "a", searched: String? = null) = ConversationRoute(
        sessionId = session,
        conversationId = ConversationRouteId("chat-a", "wire.example"),
        searchedMessageId = searched,
        entryId = WireNavEntryId(entry),
    )

    private fun profile(entry: String) = OtherUserProfileRoute(
        sessionId = session,
        targetUserId = UserProfileQualifiedId("someone", "wire.example"),
        entryId = WireNavEntryId(entry),
    )

    @Test
    fun givenChatOnStack_whenBackRemovesIt_thenItIsLeft() {
        leave.onBackStackChanged(host1, listOf(routeA()))
        leave.onBackStackChanged(host1, emptyList())

        verify(exactly = 1) { player.onChatLeft(account, chatA) }
    }

    @Test
    fun givenChatOnStack_whenSearchReplacesItWithTheSameChat_thenItIsNotLeft() {
        leave.onBackStackChanged(host1, listOf(routeA()))
        leave.onBackStackChanged(host1, listOf(routeA(entry = "a2", searched = "message")))

        verify(exactly = 0) { player.onChatLeft(any(), any()) }
    }

    @Test
    fun givenChatOnStack_whenFilesOfAnotherChatOpenOnTop_thenItIsLeft() {
        val filesOfB = ConversationMediaRoute(session, MediaConversationId("chat-b", "wire.example"))
        leave.onBackStackChanged(host1, listOf(routeA()))
        leave.onBackStackChanged(host1, listOf(routeA(), filesOfB))

        verify(exactly = 1) { player.onChatLeft(account, chatA) }
    }

    @Test
    fun givenChatOnStack_whenTheDriveFilesLinkOfAnotherChatOpensOnTop_thenItIsLeft() {
        val driveFilesOfB = ConversationFilesRoute(session, CellsFilesArguments(conversationId = "chat-b@wire.example"))
        leave.onBackStackChanged(host1, listOf(routeA()))
        leave.onBackStackChanged(host1, listOf(routeA(), driveFilesOfB))

        verify(exactly = 1) { player.onChatLeft(account, chatA) }
    }

    @Test
    fun givenChatOnStack_whenItsOwnDriveFilesOpenOnTop_thenItStaysOpen() {
        val driveFilesOfA = ConversationFilesRoute(session, CellsFilesArguments(conversationId = "chat-a@wire.example"))
        leave.onBackStackChanged(host1, listOf(routeA()))
        leave.onBackStackChanged(host1, listOf(routeA(), driveFilesOfA))

        verify(exactly = 0) { player.onChatLeft(any(), any()) }
    }

    @Test
    fun givenChatOnStack_whenTheShareScreenOpensOnTopAndIsCancelled_thenItStaysOpen() {
        val share = AuthenticatedImportMediaRoute(session)
        leave.onBackStackChanged(host1, listOf(routeA()))
        leave.onBackStackChanged(host1, listOf(routeA(), share))
        leave.onBackStackChanged(host1, listOf(routeA()))

        verify(exactly = 0) { player.onChatLeft(any(), any()) }
    }

    @Test
    fun givenChatOnStack_whenTheShareIntentOpensTheShareScreenAndItIsCancelled_thenItStaysOpen() {
        val share = AuthenticatedImportMediaRoute(session)
        leave.onBackStackChanged(host1, listOf(routeA()))
        leave.onExternalNavigation(host1, listOf(share))
        leave.onBackStackChanged(host1, listOf(routeA(), share))
        leave.onBackStackChanged(host1, listOf(routeA()))

        verify(exactly = 0) { player.onChatLeft(any(), any()) }
    }

    @Test
    fun givenChatOnStack_whenItsOwnFilesOrSearchOpenOnTop_thenItStaysOpen() {
        val filesOfA = ConversationMediaRoute(session, MediaConversationId("chat-a", "wire.example"))
        val searchInA = SearchConversationMessagesRoute(session, ConversationAuxId("chat-a", "wire.example"))
        leave.onBackStackChanged(host1, listOf(routeA()))
        leave.onBackStackChanged(host1, listOf(routeA(), filesOfA))
        leave.onBackStackChanged(host1, listOf(routeA(), filesOfA, searchInA))

        verify(exactly = 0) { player.onChatLeft(any(), any()) }
    }

    @Test
    fun givenChatOnStack_whenAProfileIsOpenedFromInsideTheChat_thenItStaysOpen() {
        leave.onBackStackChanged(host1, listOf(routeA()))
        leave.onBackStackChanged(host1, listOf(routeA(), profile("p")))

        verify(exactly = 0) { player.onChatLeft(any(), any()) }
    }

    @Test
    fun givenChatOnStack_whenAnExternalProfileLinkOpensOnTop_thenItIsLeft() {
        val linked = profile("linked")
        leave.onBackStackChanged(host1, listOf(routeA()))
        leave.onExternalNavigation(host1, listOf(linked))
        leave.onBackStackChanged(host1, listOf(routeA(), linked))

        verify(exactly = 1) { player.onChatLeft(account, chatA) }
    }

    @Test
    fun givenExternalLinkWasRejected_whenTheSameHostLaterOpensAProfileFromTheChat_thenItStaysOpen() {
        leave.onBackStackChanged(host1, listOf(routeA()))
        leave.onExternalNavigation(host1, listOf(profile("rejected")))
        leave.onBackStackChanged(host1, listOf(routeA()))
        leave.onBackStackChanged(host1, listOf(routeA(), profile("p")))

        verify(exactly = 0) { player.onChatLeft(any(), any()) }
    }

    @Test
    fun givenChatOpenInTwoHosts_whenOneHostLeavesIt_thenItIsLeftOnlyWhenTheLastHostLeaves() {
        leave.onBackStackChanged(host1, listOf(routeA()))
        leave.onBackStackChanged(host2, listOf(routeA("b")))

        leave.onBackStackChanged(host1, emptyList())
        verify(exactly = 0) { player.onChatLeft(any(), any()) }

        leave.onBackStackChanged(host2, emptyList())
        verify(exactly = 1) { player.onChatLeft(account, chatA) }
    }

    @Test
    fun givenRotation_whenTheHostRegistersAgainUnderItsSavedId_thenChatIsNotLeft() {
        leave.onBackStackChanged(host1, listOf(routeA()))
        leave.onBackStackChanged(host1, listOf(routeA()))

        verify(exactly = 0) { player.onChatLeft(any(), any()) }
    }

    @Test
    fun givenChatOpenInTwoHosts_whenTheOtherLeavesItWhileTheFirstIsRotating_thenItKeepsPlaying() {
        leave.onBackStackChanged(host1, listOf(routeA()))
        leave.onBackStackChanged(host2, listOf(routeA("b")))

        // host 1 is being recreated: it keeps its entry and has not registered again yet
        leave.onBackStackChanged(host2, emptyList())
        leave.onBackStackChanged(host1, listOf(routeA()))

        verify(exactly = 0) { player.onChatLeft(any(), any()) }
    }

    @Test
    fun givenTwoWindows_whenTheTaskOfOneIsRemoved_thenTheChatOpenInTheOtherKeepsPlaying() {
        leave.onBackStackChanged(host1, listOf(routeA()))
        leave.onBackStackChanged(host2, listOf(routeA("b")))

        leave.onTaskRemoved(liveTaskIds = setOf(host2.taskId))

        verify(exactly = 0) { player.onChatLeft(any(), any()) }
        verify(exactly = 0) { player.stopAll() }
    }

    @Test
    fun givenTwoWindowsWithDifferentChats_whenTheTaskOfOneIsRemoved_thenOnlyItsChatIsLeft() {
        val chatB = ConversationId("chat-b", "wire.example")
        val routeB = ConversationRoute(session, ConversationRouteId("chat-b", "wire.example"), entryId = WireNavEntryId("b"))
        leave.onBackStackChanged(host1, listOf(routeA()))
        leave.onBackStackChanged(host2, listOf(routeB))

        leave.onTaskRemoved(liveTaskIds = setOf(host2.taskId))

        verify(exactly = 1) { player.onChatLeft(account, chatA) }
        verify(exactly = 0) { player.onChatLeft(account, chatB) }
        verify(exactly = 0) { player.stopAll() }
    }

    @Test
    fun givenOneWindow_whenItsTaskIsRemoved_thenTheChatIsLeft() {
        leave.onBackStackChanged(host1, listOf(routeA()))

        leave.onTaskRemoved(liveTaskIds = emptySet())

        verify(exactly = 1) { player.onChatLeft(account, chatA) }
        verify(exactly = 1) { player.stopAll() }
    }

    @Test
    fun givenChatOnStack_whenHostFinishes_thenItIsLeft() {
        leave.onBackStackChanged(host1, listOf(routeA()))
        leave.onHostFinished(host1.id)
        leave.onHostFinished(host1.id) // releasing twice does nothing more

        verify(exactly = 1) { player.onChatLeft(account, chatA) }
    }
}
