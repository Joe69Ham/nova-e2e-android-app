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

import com.wire.android.feature.cells.navigation.ConversationFilesRoute
import com.wire.android.media.audiomessage.ConversationAudioMessagePlayer
import com.wire.android.navigation.routes.media.AuthenticatedImportMediaRoute
import com.wire.android.navigation.routes.media.ConversationMediaRoute
import com.wire.android.navigation.routes.media.ImagesPreviewRoute
import com.wire.android.navigation.routes.media.LoggedOutImportMediaRoute
import com.wire.android.navigation.routes.media.MediaGalleryRoute
import com.wire.android.navigation.routes.media.MessageDetailsRoute
import com.wire.android.ui.home.conversations.AddMembersSearchRoute
import com.wire.android.ui.home.conversations.ConversationFoldersRoute
import com.wire.android.ui.home.conversations.ConversationRoute
import com.wire.android.ui.home.conversations.DebugConversationRoute
import com.wire.android.ui.home.conversations.PromoteAdminRoute
import com.wire.android.ui.home.conversations.SearchConversationMessagesRoute
import com.wire.android.ui.home.conversations.details.ConversationDetailsRoute
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.user.UserId
import com.wire.navigation.WireNavEntryId
import com.wire.navigation.WireRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/** Account plus chat. Entry id and search arguments are not part of the identity of an open chat. */
data class OpenChat(val accountId: UserId, val conversationId: ConversationId)

private fun ConversationRoute.toOpenChat() = OpenChat(
    accountId = UserId(sessionId.value, sessionId.domain),
    conversationId = ConversationId(conversationId.value, conversationId.domain),
)

/** The chat a screen belongs to: the chat itself, its media, message details, search and group details. */
internal fun WireRoute.chatScope(): ConversationId? = when (this) {
    is ConversationRoute -> ConversationId(conversationId.value, conversationId.domain)
    is ConversationMediaRoute -> ConversationId(conversationId.value, conversationId.domain)
    is ImagesPreviewRoute -> ConversationId(conversationId.value, conversationId.domain)
    is MediaGalleryRoute -> ConversationId(conversationId.value, conversationId.domain)
    is MessageDetailsRoute -> ConversationId(conversationId.value, conversationId.domain)
    is SearchConversationMessagesRoute -> ConversationId(conversationId.value, conversationId.domain)
    is ConversationFoldersRoute -> ConversationId(conversationId.value, conversationId.domain)
    is PromoteAdminRoute -> ConversationId(conversationId.value, conversationId.domain)
    is AddMembersSearchRoute -> ConversationId(conversationId.value, conversationId.domain)
    is DebugConversationRoute -> ConversationId(conversationId.value, conversationId.domain)
    is ConversationDetailsRoute -> ConversationId(conversationId.value, conversationId.domain)
    is ConversationFilesRoute -> args.conversationId?.toConversationIdOrNull()
    else -> null
}

private fun WireRoute.isShareScreen() = this is AuthenticatedImportMediaRoute || this is LoggedOutImportMediaRoute

/** Parses the "value@domain" form used by route arguments that carry a chat id as text. */
private fun String.toConversationIdOrNull(): ConversationId? {
    val at = lastIndexOf('@')
    if (at <= 0 || at == lastIndex) return null
    return ConversationId(substring(0, at), substring(at + 1))
}

/**
 * Chats that are open on this stack. A chat stays open while the screens above it belong to it, or belong to no chat
 * and were opened from inside the app (profile, settings). A screen of another chat on top leaves it, and so does a
 * screen that an external link or notification put on top ([external]): such a link is a new start, not a sub-page.
 */
internal fun List<WireRoute>.openChats(external: Set<WireNavEntryId> = emptySet()): Set<OpenChat> =
    mapIndexedNotNull { index, route ->
        val chat = (route as? ConversationRoute)?.toOpenChat() ?: return@mapIndexedNotNull null
        val covered = subList(index + 1, size).any { above ->
            val scope = above.chatScope()
            scope != chat.conversationId && (scope != null || above.entryId in external)
        }
        chat.takeUnless { covered }
    }.toSet()

/**
 * One navigation host (window). [id] is kept in saved state, so it survives rotation and other configuration changes.
 * [taskId] is the recents task the host lives in.
 */
data class PlaybackHost(val id: String, val taskId: Int)

/**
 * Open chats per navigation host, updated on every confirmed back stack change.
 * A chat counts as left when no host shows it any more. Rotation, lock and HOME do not change a back stack, and a host
 * that is recreated for a configuration change keeps its entry under the same [PlaybackHost.id].
 */
@SingleIn(AppScope::class)
class ChatPlaybackLeave @Inject constructor(private val player: ConversationAudioMessagePlayer) {
    private class HostState(val taskId: Int, val chats: Set<OpenChat>, val external: Set<WireNavEntryId>)

    private val hosts = HashMap<String, HostState>()

    /**
     * Called before an external link or notification navigates [host] to [destinations].
     * The share screen is an overlay, not a new start: cancelling it returns to the chat, and picking a chat to share
     * into opens another chat, which leaves this one anyway.
     */
    fun onExternalNavigation(host: PlaybackHost, destinations: List<WireRoute>) = synchronized(hosts) {
        val state = hosts[host.id]
        hosts[host.id] = HostState(
            taskId = host.taskId,
            chats = state?.chats.orEmpty(),
            external = state?.external.orEmpty() + destinations.filterNot { it.isShareScreen() }.map { it.entryId },
        )
    }

    /** Called with the whole stack after every confirmed change of [host], and when the host registers. */
    fun onBackStackChanged(host: PlaybackHost, current: List<WireRoute>) {
        val left = synchronized(hosts) {
            val state = hosts[host.id]
            val onStack = current.mapTo(HashSet()) { it.entryId }
            val external = state?.external.orEmpty().filterTo(HashSet()) { it in onStack }
            val now = current.openChats(external)
            hosts[host.id] = HostState(host.taskId, now, external)
            (state?.chats.orEmpty() - now).filterNot(::isOpenSomewhere)
        }
        left.forEach(::leave)
    }

    /** [hostId] finishes for good (not a configuration change): its chats are left unless another host shows them. */
    fun onHostFinished(hostId: String) {
        val left = synchronized(hosts) { removeHosts(setOf(hostId)) }
        left.forEach(::leave)
    }

    /**
     * A task of the app was swiped away from recents. [liveTaskIds] are the tasks of the app that still exist.
     * Hosts in any other task are gone; their chats are left unless a live task still shows them.
     * When no host is left at all, nothing can show the chat any more.
     */
    fun onTaskRemoved(liveTaskIds: Set<Int>) {
        val (left, noHostLeft) = synchronized(hosts) {
            val gone = hosts.filterValues { it.taskId !in liveTaskIds }.keys
            removeHosts(gone) to hosts.isEmpty()
        }
        left.forEach(::leave)
        if (noHostLeft) player.stopAll()
    }

    private fun removeHosts(ids: Set<String>): List<OpenChat> {
        val removed = ids.mapNotNull { hosts.remove(it) }.flatMap { it.chats }.toSet()
        return removed.filterNot(::isOpenSomewhere)
    }

    private fun isOpenSomewhere(chat: OpenChat) = hosts.values.any { chat in it.chats }

    private fun leave(chat: OpenChat) = player.onChatLeft(chat.accountId, chat.conversationId)
}
