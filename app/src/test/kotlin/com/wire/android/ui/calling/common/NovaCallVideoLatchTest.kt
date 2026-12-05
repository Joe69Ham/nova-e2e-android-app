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

import com.wire.kalium.logic.data.id.ConversationId
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NovaCallVideoLatchTest {

    private val chat = ConversationId("latch-chat", "wire.example")

    @Test
    fun givenCameraOnWhileCallingOut_whenCallConnects_thenItIsAVideoCall() {
        NovaCallVideoLatch.startCall(chat)
        NovaCallVideoLatch.markVideo(chat)

        assertTrue(NovaCallVideoLatch.isVideo(chat))
    }

    @Test
    fun givenPreviousVideoCall_whenANewCallOfTheChatStarts_thenItStartsAsAudio() {
        NovaCallVideoLatch.markVideo(chat)
        NovaCallVideoLatch.startCall(chat)

        assertFalse(NovaCallVideoLatch.isVideo(chat))
    }
}
