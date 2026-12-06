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
package com.wire.android.ui.calling.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.saveable.rememberSaveable
import com.wire.kalium.logic.data.id.ConversationId
import java.util.concurrent.ConcurrentHashMap

/**
 * Whether the current 1:1 call is a video call (Joe 05.12.: with both cameras off it stays one).
 * A call becomes video once a camera was on, already while ringing or calling out. Screen sharing alone does not
 * make a call video. The mark lives for the process, keyed by chat, and every new ringing or outgoing screen of
 * that chat starts it again, so the next call does not inherit it.
 */
object NovaCallVideoLatch {
    private val videoCalls: MutableSet<ConversationId> = ConcurrentHashMap.newKeySet()

    fun startCall(conversationId: ConversationId) {
        videoCalls.remove(conversationId)
    }

    fun markVideo(conversationId: ConversationId) {
        videoCalls.add(conversationId)
    }

    fun isVideo(conversationId: ConversationId): Boolean = conversationId in videoCalls
}

/** Ringing and outgoing screens: a new call of this chat starts without the mark and gets it once a camera is on. */
@Composable
internal fun TrackCallVideoBeforeConnect(conversationId: ConversationId, cameraOn: Boolean) {
    // Once per ringing or outgoing screen of a call: saveable, so a rotation or a recreated screen keeps the mark.
    // Runs during composition, before the SideEffect below, so a camera that is already on keeps its mark.
    rememberSaveable(conversationId) {
        NovaCallVideoLatch.startCall(conversationId)
        true
    }
    if (cameraOn) {
        SideEffect { NovaCallVideoLatch.markVideo(conversationId) }
    }
}
