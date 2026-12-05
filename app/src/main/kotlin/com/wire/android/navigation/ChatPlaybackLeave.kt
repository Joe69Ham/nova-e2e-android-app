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

import com.wire.android.media.audiomessage.ConversationAudioMessagePlayer
import com.wire.android.ui.home.conversations.ConversationRoute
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

internal fun List<WireRoute>.openChats(): Set<OpenChat> = mapNotNull { (it as? ConversationRoute)?.toOpenChat() }.toSet()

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

    /** [host] goes away for a configuration change; it registers again with its restored stack. */
    fun onHostDetached(host: Any) {
        hosts.remove(host)
    }

    private fun isOpenSomewhere(chat: OpenChat) = hosts.values.any { chat in it }

    private fun leave(chat: OpenChat) = player.onChatLeft(chat.accountId, chat.conversationId)
}
