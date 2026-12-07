/*
 * Nova E2E
 * Copyright (C) 2026 Avegando AI Labs LLC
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

package com.wire.android.ui.calling

import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.user.UserId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NovaAutoRingSessionTest {

    @Test
    fun `ring, missed end screen and ringing again keep capture protection and the account watch`() {
        val session = NovaAutoRingSession()
        session.begin(AUTO)
        session.markVerified(AUTO)
        // Screen sharing is running and the account's screenshot setting is off.
        assertTrue(session.captureProtected(screenshotSettingEnabled = false))

        // Missed: the end screen of the same request is shown (the activity keeps its request).
        assertTrue(session.captureProtected(screenshotSettingEnabled = false))
        assertEquals(USER, session.watchedAccount())
        assertEquals(NO_LOCK_SCREEN, novaCallWindowFlags(endScreenShown = true, incomingCall = true, autoRinging = true))

        // The same conversation rings again behind the end screen: still the automatic activity.
        assertTrue(session.shows(INCOMING))
        assertTrue(session.captureProtected(screenshotSettingEnabled = false))
        assertEquals(USER, session.watchedAccount())
        val ringingAgain = novaCallWindowFlags(endScreenShown = false, incomingCall = true, autoRinging = true)
        assertFalse(ringingAgain.showWhenLocked || ringingAgain.turnScreenOn || ringingAgain.dismissKeyguard)
    }

    @Test
    fun `a tap on the same ringing call keeps the automatic origin`() {
        val session = verifiedSession()
        assertFalse(session.onUserRequest(INCOMING))
        assertTrue(session.captureProtected(screenshotSettingEnabled = false))
    }

    @Test
    fun `a route the user starts ends the automatic origin and normal rules apply`() {
        listOf(
            INCOMING.copy(screen = CallActivityScreen.Starting(StartingCallScreenType.Outgoing)),
            INCOMING.copy(conversationId = OTHER_CONVERSATION),
            INCOMING.copy(userId = OTHER_USER),
        ).forEach { request ->
            val session = verifiedSession()
            assertTrue(session.onUserRequest(request))
            assertFalse(session.captureProtected(screenshotSettingEnabled = false))
            assertTrue(session.captureProtected(screenshotSettingEnabled = true))
            assertNull(session.watchedAccount())
            assertTrue(session.lockScreenFlagsAllowed(isIncomingCall = true))
        }
    }

    @Test
    fun `an automatic activity never gets lock-screen flags`() {
        val session = NovaAutoRingSession()
        assertTrue(session.lockScreenFlagsAllowed(isIncomingCall = true))
        session.begin(AUTO)
        assertFalse(session.lockScreenFlagsAllowed(isIncomingCall = true))
        assertFalse(session.lockScreenFlagsAllowed(isIncomingCall = false))

        val flags = novaCallWindowFlags(endScreenShown = false, incomingCall = true, autoRinging = true)
        assertEquals(NovaCallWindowFlags(keepScreenOn = true, showWhenLocked = false, turnScreenOn = false, dismissKeyguard = false), flags)
        // A ringing screen opened by a tap keeps today's lock-screen behaviour.
        assertTrue(novaCallWindowFlags(endScreenShown = false, incomingCall = true).showWhenLocked)
    }

    @Test
    fun `the Nova app lock or the device lock close an automatic activity on resume`() {
        val session = NovaAutoRingSession()
        assertFalse(session.mustCloseOnResume(isAppLocked = true, isDeviceLocked = true))
        session.begin(AUTO)
        assertTrue(session.mustCloseOnResume(isAppLocked = true, isDeviceLocked = false))
        assertTrue(session.mustCloseOnResume(isAppLocked = false, isDeviceLocked = true))
        assertFalse(session.mustCloseOnResume(isAppLocked = false, isDeviceLocked = false))
    }

    @Test
    fun `a recreated automatic activity waits for the check again`() {
        val session = NovaAutoRingSession()
        val restored = AUTO.copy(token = null)
        session.begin(restored)
        assertTrue(session.isWaitingForCheck(INCOMING))
        assertNull(session.watchedAccount())
        assertTrue(session.captureProtected(screenshotSettingEnabled = false))

        session.markVerified(restored)
        assertFalse(session.isWaitingForCheck(INCOMING))
        assertEquals(USER, session.watchedAccount())
    }

    @Test
    fun `only the drawn ringing content of exactly the checked attempt is confirmed, once`() {
        val notVerified = NovaAutoRingSession().apply { begin(AUTO) }
        assertNull(notVerified.confirmDrawn(CONVERSATION, "attempt-1"))

        val session = verifiedSession()
        // A newer attempt took over the screen before it drew, or nothing rings: never confirmed for the checked one.
        assertNull(session.confirmDrawn(CONVERSATION, "attempt-2"))
        assertNull(session.confirmDrawn(CONVERSATION, null))
        assertNull(session.confirmDrawn(OTHER_CONVERSATION, "attempt-1"))

        assertEquals(AUTO.copy(verified = true), session.confirmDrawn(CONVERSATION, "attempt-1"))
        assertNull(session.confirmDrawn(CONVERSATION, "attempt-1"))
    }

    @Test
    fun `without a checked attempt id the drawn attempt is the one confirmed`() {
        val auto = AUTO.copy(attemptId = null)
        val session = NovaAutoRingSession().apply {
            begin(auto)
            markVerified(auto)
        }
        assertEquals("attempt-3", session.confirmDrawn(CONVERSATION, "attempt-3")?.attemptId)
    }

    @Test
    fun `content is released only in front with focus, checked and within the reservation`() {
        assertTrue(novaAutoReleaseAllowed(inFrontWithFocus = true, checkPassed = true, reservationValid = true))
        assertFalse(novaAutoReleaseAllowed(inFrontWithFocus = false, checkPassed = true, reservationValid = true))
        assertFalse(novaAutoReleaseAllowed(inFrontWithFocus = true, checkPassed = false, reservationValid = true))
        assertFalse(novaAutoReleaseAllowed(inFrontWithFocus = true, checkPassed = true, reservationValid = false))
    }

    private fun verifiedSession() = NovaAutoRingSession().apply {
        begin(AUTO)
        markVerified(AUTO)
    }

    companion object {
        private val USER = UserId("user", "domain")
        private val OTHER_USER = UserId("other-user", "domain")
        private val CONVERSATION = ConversationId("conversation", "domain")
        private val OTHER_CONVERSATION = ConversationId("other-conversation", "domain")
        private val AUTO = NovaAutoRing(USER, CONVERSATION, attemptId = "attempt-1", token = "token-1")
        private val INCOMING = CallActivityRequest(
            userId = USER,
            conversationId = CONVERSATION,
            screen = CallActivityScreen.Starting(StartingCallScreenType.Incoming),
            shouldAnswerCall = false,
        )
        private val NO_LOCK_SCREEN =
            NovaCallWindowFlags(keepScreenOn = false, showWhenLocked = false, turnScreenOn = false, dismissKeyguard = false)
    }
}
