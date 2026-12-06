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
import com.wire.android.navigation.routes.media.ConversationMediaRoute
import com.wire.android.navigation.routes.media.ImagesPreviewRoute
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
import com.wire.navigation.WireRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.util.concurrent.ConcurrentHashMap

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

/** Parses the "value@domain" form used by route arguments that carry a chat id as text. */
private fun String.toConversationIdOrNull(): ConversationId? {
    val at = lastIndexOf('@')
    if (at <= 0 || at == lastIndex) return null
    return ConversationId(substring(0, at), substring(at + 1))
}

/**
 * Chats that are open on this stack. A chat stays open while the screens above it belong to it or to no chat
 * (profile, settings). A screen of another chat on top (e.g. a link to the files of chat B) leaves it.
 */
internal fun List<WireRoute>.openChats(): Set<OpenChat> = mapIndexedNotNull { index, route ->
    val chat = (route as? ConversationRoute)?.toOpenChat() ?: return@mapIndexedNotNull null
    val coveredByOtherChat = subList(index + 1, size).any { above ->
        above.chatScope().let { it != null && it != chat.conversationId }
    }
    chat.takeUnless { coveredByOtherChat }
}.toSet()

/**
 * Open chats per navigation host, updated on every confirmed back stack change.
 * A chat counts as left when no host shows it any more. Rotation, lock and HOME do not change a back stack.
 */
@SingleIn(AppScope::class)
class ChatPlaybackLeave @Inject constructor(private val player: ConversationAudioMessagePlayer) {
    private val hosts = ConcurrentHashMap<Any, Set<OpenChat>>()

    /** Called with the stack before and after one confirmed change of [host]. */
    fun onBackStackChanged(host: Any, previous: List<WireRoute>, current: List<WireRoute>) {
        val now = current.openChats()
        hosts[host] = now
        (previous.openChats() - now).filterNot(::isOpenSomewhere).forEach(::leave)
    }

    /** [host] finishes for good (not a configuration change): its chats are left unless another host shows them. */
    fun onHostFinished(host: Any) {
        val removed = hosts.remove(host).orEmpty()
        removed.filterNot(::isOpenSomewhere).forEach(::leave)
    }

    /**
     * A task of the app was swiped away from recents. Hosts of that task are finishing or destroyed by now; their chats
     * are left unless another task still shows them. When no host is left at all, nothing can show the chat any more.
     */
    fun onTaskRemoved() {
        hosts.keys
            .filter { host -> (host as? android.app.Activity)?.let { it.isFinishing || it.isDestroyed } == true }
            .forEach(::onHostFinished)
        if (hosts.isEmpty()) player.stopAll()
    }

    /** [host] goes away for a configuration change; it registers again with its restored stack. */
    fun onHostDetached(host: Any) {
        hosts.remove(host)
    }

    private fun isOpenSomewhere(chat: OpenChat) = hosts.values.any { chat in it }

    private fun leave(chat: OpenChat) = player.onChatLeft(chat.accountId, chat.conversationId)
}
