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

package com.wire.kalium.logic.data.call

import com.wire.kalium.logic.data.conversation.ClientId
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.framework.TestUser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class NovaCallDeclineTest {

    @Test
    fun givenSessid_whenEncoding_thenItIsExactlyTheSharedV1Example() {
        assertEquals(EXAMPLE_V1, NovaCallDecline.encode("caller-session"))
    }

    @Test
    fun givenSharedV1Example_whenDecoding_thenAllFieldsAreRead() {
        val signal = NovaCallDecline.decodeSignal(EXAMPLE_V1)
        assertEquals("caller-session", signal?.sessid)
        assertTrue(signal?.isVersion1 == true)
        assertFalse(NovaCallDecline.decodeSignal(EXAMPLE_V1.replace("\"nova_v\":1", "\"nova_v\":\"1\""))?.isVersion1 == true)
        assertFalse(NovaCallDecline.decodeSignal(EXAMPLE_V1.replace("\"nova_v\":1", "\"nova_v\":1.5"))?.isVersion1 == true)
        assertFalse(NovaCallDecline.decodeSignal(EXAMPLE_V1.replace(",\"nova_v\":1", ""))?.isVersion1 == true)
        assertNull(NovaCallDecline.decodeSignal("""{"type":"REJECT","sessid":"x"}"""))
        assertNull(NovaCallDecline.decodeSignal("not json"))
    }

    @Test
    fun givenAvsMessages_whenReadingTheOfferSessid_thenOnlyOffersCount() {
        assertEquals("s1", NovaCallDecline.offerSessid("""{"version":"3.0","type":"SETUP","resp":false,"sessid":"s1"}"""))
        assertEquals("s2", NovaCallDecline.offerSessid("""{"type":"SETUP","sessid":"s2"}"""))
        assertEquals("s3", NovaCallDecline.offerSessid("""{"type":"CONFSTART","resp":false,"sessid":"s3","props":{}}"""))
        assertNull(NovaCallDecline.offerSessid("""{"type":"SETUP","resp":true,"sessid":"s4"}"""))
        assertNull(NovaCallDecline.offerSessid("""{"type":"REJECT","sessid":"s5"}"""))
        assertNull(NovaCallDecline.offerSessid("""{"type":"SETUP","resp":false,"sessid":""}"""))
        assertNull(NovaCallDecline.offerSessid("garbage"))
        assertNull(NovaCallDecline.offerSessid("""{"type":"SETUP","resp":[],"sessid":"s6"}"""))
        assertNull(NovaCallDecline.offerSessid("""{"type":"SETUP","resp":"false","sessid":"s7"}"""))
    }

    @Test
    fun givenOwnOffer_whenConsuming_thenOnlyTheSameAttemptMatchesAndOnlyOnce() {
        val decline = NovaCallDecline()
        decline.onOwnOffer(CONVERSATION, "first")
        decline.onOwnOffer(CONVERSATION, "second")

        assertFalse(decline.consumeOwnOffer(CONVERSATION, "first"))
        assertFalse(decline.consumeOwnOffer(OTHER_CONVERSATION, "second"))
        assertTrue(decline.consumeOwnOffer(CONVERSATION, "second"))
        assertFalse(decline.consumeOwnOffer(CONVERSATION, "second"))

        decline.onOwnOffer(CONVERSATION, "second") // AVS re-sends the declined offer
        assertFalse(decline.consumeOwnOffer(CONVERSATION, "second"))
    }

    @Test
    fun givenNewOwnCall_whenCreated_thenThePreviousOfferAndDeclineAreForgotten() {
        val decline = NovaCallDecline()
        decline.onOwnOffer(CONVERSATION, "previous")
        decline.markDeclinedByCallee(CONVERSATION)

        decline.onCallCreated(CONVERSATION, isOwnOutgoing = true)

        assertFalse(decline.consumeOwnOffer(CONVERSATION, "previous"))
        assertTrue(decline.declinedByCallee.value.isEmpty())
    }

    @Test
    fun givenNewOwnCall_whenALateOfferCallbackOfThePreviousAttemptArrives_thenItCannotBecomeCurrent() {
        val decline = NovaCallDecline()
        decline.onOwnOffer(CONVERSATION, "attempt-a")
        decline.onCallCreated(CONVERSATION, isOwnOutgoing = true) // attempt B starts
        decline.onOwnOffer(CONVERSATION, "attempt-a") // late send callback of A

        assertFalse(decline.consumeOwnOffer(CONVERSATION, "attempt-a"))
    }

    @Test
    fun givenNativeAnswer_whenANewOwnCallStarts_thenTheAnswerFlagIsReset() {
        val decline = NovaCallDecline()
        decline.onNativeAnswered(CONVERSATION)
        assertTrue(decline.isNativelyAnswered(CONVERSATION))

        decline.onCallCreated(CONVERSATION, isOwnOutgoing = true)

        assertFalse(decline.isNativelyAnswered(CONVERSATION))
    }

    @Test
    fun givenRingingCall_whenTakingTheOfferToDecline_thenOnlyTheOfferAvsRingsForIsUsed() {
        val decline = NovaCallDecline()
        val ringing = NovaCallDecline.IncomingOffer(TestUser.OTHER_USER_ID, ClientId("phone"), "ringing", Instant.fromEpochSeconds(100))
        // Later offers of the same client and of another client do not displace the one AVS rings for.
        decline.onIncomingOffer(CONVERSATION, ringing)
        decline.onIncomingOffer(CONVERSATION, ringing.copy(sessid = "later", time = Instant.fromEpochSeconds(103)))
        decline.onIncomingOffer(CONVERSATION, ringing.copy(callerClientId = ClientId("tablet"), sessid = "tablet", time = Instant.fromEpochSeconds(100)))
        decline.onNativeRinging(CONVERSATION, TestUser.OTHER_USER_ID, ClientId("phone"), messageEpochSeconds = 100)

        assertEquals(ringing, decline.takeRingingOffer(CONVERSATION))
        assertNull(decline.takeRingingOffer(CONVERSATION))
    }

    @Test
    fun givenTheSameOfferDeliveredTwice_whenTakingTheOfferToDecline_thenItIsStillUnambiguous() {
        val decline = NovaCallDecline()
        val offer = NovaCallDecline.IncomingOffer(TestUser.OTHER_USER_ID, ClientId("phone"), "a", Instant.fromEpochSeconds(100))
        decline.onIncomingOffer(CONVERSATION, offer)
        decline.onIncomingOffer(CONVERSATION, offer)
        decline.onNativeRinging(CONVERSATION, TestUser.OTHER_USER_ID, ClientId("phone"), messageEpochSeconds = 100)

        assertEquals(offer, decline.takeRingingOffer(CONVERSATION))
    }

    @Test
    fun givenUnclearOrMissingOffer_whenTakingTheOfferToDecline_thenNothingIsSent() {
        val decline = NovaCallDecline()
        val offer = NovaCallDecline.IncomingOffer(TestUser.OTHER_USER_ID, ClientId("phone"), "a", Instant.fromEpochSeconds(100))
        decline.onNativeRinging(CONVERSATION, TestUser.OTHER_USER_ID, ClientId("phone"), messageEpochSeconds = 100)
        assertNull(decline.takeRingingOffer(CONVERSATION)) // tap before the offer was stored

        decline.onIncomingOffer(CONVERSATION, offer)
        decline.onIncomingOffer(CONVERSATION, offer.copy(sessid = "b")) // two offers in the same second
        assertNull(decline.takeRingingOffer(CONVERSATION))
        assertNull(NovaCallDecline().takeRingingOffer(CONVERSATION))
    }

    @Test
    fun givenIncomingCallCreated_whenItWasDeclinedBefore_thenTheDeclineIsForgottenButOwnOfferKept() {
        val decline = NovaCallDecline()
        decline.onOwnOffer(CONVERSATION, "own")
        decline.markDeclinedByCallee(CONVERSATION)

        decline.onCallCreated(CONVERSATION, isOwnOutgoing = false)

        assertTrue(decline.declinedByCallee.value.isEmpty())
        assertTrue(decline.consumeOwnOffer(CONVERSATION, "own"))
    }

    @Test
    fun givenMoreConversationsThanTheLimit_whenRemembering_thenTheOldestIsDropped() {
        val decline = NovaCallDecline(maxEntries = 2)
        decline.onOwnOffer(conversation(1), "a")
        decline.onOwnOffer(conversation(2), "b")
        decline.onOwnOffer(conversation(3), "c")

        assertFalse(decline.consumeOwnOffer(conversation(1), "a"))
        assertTrue(decline.consumeOwnOffer(conversation(2), "b"))
        assertTrue(decline.consumeOwnOffer(conversation(3), "c"))
    }

    private companion object {
        /** Identical to nova-reject-v1-beispiel.json (shared with iOS). */
        const val EXAMPLE_V1 = """{"type":"NOVA_REJECT","nova_v":1,"sessid":"caller-session"}"""
        val CONVERSATION = conversation(0)
        val OTHER_CONVERSATION = conversation(99)
        fun conversation(index: Int) = ConversationId("conversation-$index", "domain")
    }
}
