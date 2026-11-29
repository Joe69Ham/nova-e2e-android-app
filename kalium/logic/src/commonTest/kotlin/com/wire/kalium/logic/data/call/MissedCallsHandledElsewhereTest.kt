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

import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.user.UserId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class MissedCallsHandledElsewhereTest {

    @Test
    fun givenAnswerOnAnotherClientBeforeMissedReport_thenClaimIsRefused() {
        val tracker = MissedCallsHandledElsewhere()
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT, null)

        assertNull(tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 8.seconds, null))

        assertFalse(tracker.tryClaimForPersisting(KEY))
    }

    @Test
    fun givenAnswerOnAnotherClientAfterMissedCallWasStored_thenThatMessageIdIsReturnedOnce() {
        val tracker = MissedCallsHandledElsewhere()
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT, null)
        assertTrue(tracker.tryClaimForPersisting(KEY))
        assertFalse(tracker.onPersisted(KEY, MESSAGE_ID))

        assertEquals(
            MissedCallsHandledElsewhere.StoredMissedCall(KEY, MESSAGE_ID),
            tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 8.seconds, null)
        )
        // A second REJECT copy (the other self conversation) must not delete anything again.
        assertNull(tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 8.seconds, null))
    }

    @Test
    fun givenAnswerWhileMissedCallIsBeingStored_thenOnPersistedAsksToDeleteIt() {
        val tracker = MissedCallsHandledElsewhere()
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT, null)
        assertTrue(tracker.tryClaimForPersisting(KEY))

        assertNull(tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 8.seconds, null))

        assertTrue(tracker.onPersisted(KEY, MESSAGE_ID))
    }

    @Test
    fun givenNoAnswerOrReject_thenMissedCallIsClaimed() {
        val tracker = MissedCallsHandledElsewhere()
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT, null)

        assertTrue(tracker.tryClaimForPersisting(KEY))
    }

    @Test
    fun givenAnswerOutsideTheWindow_thenMissedCallStays() {
        val tracker = MissedCallsHandledElsewhere()
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT, null)

        tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + MissedCallsHandledElsewhere.ANSWER_WINDOW + 1.seconds, null)

        assertTrue(tracker.tryClaimForPersisting(KEY))
    }

    @Test
    fun givenAnswerBeforeTheSetup_thenMissedCallStays() {
        val tracker = MissedCallsHandledElsewhere()
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT, null)

        tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT - 1.milliseconds, null)

        assertTrue(tracker.tryClaimForPersisting(KEY))
    }

    @Test
    fun givenAnswerInAnotherConversation_thenMissedCallStays() {
        val tracker = MissedCallsHandledElsewhere()
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT, null)

        tracker.onHandledOnAnotherSelfClient(ConversationId("other", "wire.com"), SETUP_AT + 5.seconds, null)

        assertTrue(tracker.tryClaimForPersisting(KEY))
    }

    @Test
    fun givenTwoCallsInTheSameConversation_whenOnlyTheSecondIsAnswered_thenTheFirstStaysMissed() {
        val tracker = MissedCallsHandledElsewhere()
        val secondSetup = SETUP_AT + 40.seconds
        val secondKey = KEY.copy(setupEpochSeconds = secondSetup.epochSeconds)
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT, null)
        tracker.onIncomingSetup(CONVERSATION, CALLER, secondSetup, null)

        tracker.onHandledOnAnotherSelfClient(CONVERSATION, secondSetup + 5.seconds, null)

        assertTrue(tracker.tryClaimForPersisting(KEY))
        assertFalse(tracker.tryClaimForPersisting(secondKey))
    }

    @Test
    fun givenAnswerAndMissedReportForAnotherCaller_thenMissedCallStays() {
        val tracker = MissedCallsHandledElsewhere()
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT, null)
        tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 5.seconds, null)

        assertTrue(tracker.tryClaimForPersisting(KEY.copy(callerId = UserId("someone-else", "wire.com"))))
    }

    @Test
    fun givenAnswerWithoutAnyKnownSetup_thenNothingIsSuppressed() {
        val tracker = MissedCallsHandledElsewhere()

        assertNull(tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 5.seconds, null))

        assertTrue(tracker.tryClaimForPersisting(KEY))
    }

    @Test
    fun givenMoreCallsThanTheLimit_thenOnlyTheNewestAreKept() {
        val tracker = MissedCallsHandledElsewhere(maxEntries = 2)
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT, null)
        tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 1.seconds, null)
        repeat(3) { index ->
            val time = SETUP_AT + (index + 1).minutes * 10
            tracker.onIncomingSetup(CONVERSATION, CALLER, time, null)
            tracker.onHandledOnAnotherSelfClient(CONVERSATION, time + 1.seconds, null)
        }

        // The oldest handled call was evicted, so in doubt it is shown as missed.
        assertTrue(tracker.tryClaimForPersisting(KEY))
    }

    @Test
    fun givenAnswerCarriesTheSessionOfAnOlderSetup_thenThatSetupIsHandledAndTheNewerStaysMissed() {
        val tracker = MissedCallsHandledElsewhere()
        val secondSetup = SETUP_AT + 20.seconds
        val secondKey = KEY.copy(setupEpochSeconds = secondSetup.epochSeconds)
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT, "session-a")
        tracker.onIncomingSetup(CONVERSATION, CALLER, secondSetup, "session-b")

        tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 40.seconds, "session-a")

        assertFalse(tracker.tryClaimForPersisting(KEY))
        assertTrue(tracker.tryClaimForPersisting(secondKey))
    }

    @Test
    fun givenAnswerWithAnUnknownOrMissingSession_thenTheNewestSetupInTheWindowIsTaken() {
        listOf("answering-client-session", null, "").forEach { answerSession ->
            val tracker = MissedCallsHandledElsewhere()
            val secondSetup = SETUP_AT + 20.seconds
            val secondKey = KEY.copy(setupEpochSeconds = secondSetup.epochSeconds)
            tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT, "session-a")
            tracker.onIncomingSetup(CONVERSATION, CALLER, secondSetup, null)

            tracker.onHandledOnAnotherSelfClient(CONVERSATION, secondSetup + 5.seconds, answerSession)

            assertTrue(tracker.tryClaimForPersisting(KEY), "answer session: $answerSession")
            assertFalse(tracker.tryClaimForPersisting(secondKey), "answer session: $answerSession")
        }
    }

    @Test
    fun givenMatchingSessionOutsideTheWindow_thenItIsNotUsed() {
        val tracker = MissedCallsHandledElsewhere()
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT, "session-a")

        tracker.onHandledOnAnotherSelfClient(
            CONVERSATION, SETUP_AT + MissedCallsHandledElsewhere.ANSWER_WINDOW + 1.seconds, "session-a"
        )

        assertTrue(tracker.tryClaimForPersisting(KEY))
    }

    @Test
    fun givenRowAlreadyExisted_whenAnswerArrivesLater_thenNothingIsDeletedAndTheStateEnds() {
        val tracker = MissedCallsHandledElsewhere()
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT, null)
        assertTrue(tracker.tryClaimForPersisting(KEY))
        tracker.onNotStored(KEY)

        assertNull(tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 8.seconds, null))
        // The state is final: a repeated report is refused instead of staying half-claimed.
        assertFalse(tracker.tryClaimForPersisting(KEY))
    }

    @Test
    fun givenDuplicateReportAfterThisProcessStoredIt_thenTheStoredIdIsKept() {
        val tracker = MissedCallsHandledElsewhere()
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT, null)
        assertTrue(tracker.tryClaimForPersisting(KEY))
        assertFalse(tracker.onPersisted(KEY, MESSAGE_ID))
        assertTrue(tracker.tryClaimForPersisting(KEY))
        tracker.onNotStored(KEY)

        assertEquals(
            MissedCallsHandledElsewhere.StoredMissedCall(KEY, MESSAGE_ID),
            tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 8.seconds, null)
        )
    }

    @Test
    fun givenAnswerAlreadyKnown_whenNotStoredIsReported_thenTheCallStaysHandled() {
        val tracker = MissedCallsHandledElsewhere()
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT, null)
        tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 8.seconds, null)

        tracker.onNotStored(KEY)

        assertFalse(tracker.tryClaimForPersisting(KEY))
    }

    @Test
    fun givenTwoCallersWithOneSetupEach_whenTheLaterCallIsAnswered_thenOnlyTheEarlierCallerStaysMissed() {
        val tracker = MissedCallsHandledElsewhere()
        val secondSetup = SETUP_AT + 20.seconds
        val secondKey = MissedCallsHandledElsewhere.CallKey(CONVERSATION, OTHER_CALLER, secondSetup.epochSeconds)
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT, null)
        tracker.onIncomingSetup(CONVERSATION, OTHER_CALLER, secondSetup, null)

        tracker.onHandledOnAnotherSelfClient(CONVERSATION, secondSetup + 5.seconds, null)

        assertTrue(tracker.tryClaimForPersisting(KEY))
        assertFalse(tracker.tryClaimForPersisting(secondKey))
    }

    @Test
    fun givenTwoCallersWithOneSetupEach_whenTheEarlierCallIsAnsweredBeforeTheSecondSetup_thenTheLaterStaysMissed() {
        val tracker = MissedCallsHandledElsewhere()
        val secondSetup = SETUP_AT + 20.seconds
        val secondKey = MissedCallsHandledElsewhere.CallKey(CONVERSATION, OTHER_CALLER, secondSetup.epochSeconds)
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT, null)
        tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 5.seconds, null)
        tracker.onIncomingSetup(CONVERSATION, OTHER_CALLER, secondSetup, null)

        assertFalse(tracker.tryClaimForPersisting(KEY))
        assertTrue(tracker.tryClaimForPersisting(secondKey))
    }

    @Test
    fun givenStoredMissedCallAndARecallWhoseSetupNeverArrived_whenTheRecallIsAnswered_thenTheFirstCallStaysMissed() {
        val tracker = MissedCallsHandledElsewhere()
        // Call A at 0 s is missed and stored. Call B at 60 s never reaches this device; B is answered at 70 s.
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT, null)
        assertTrue(tracker.tryClaimForPersisting(KEY))
        assertFalse(tracker.onPersisted(KEY, MESSAGE_ID))

        assertNull(tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 70.seconds, null))
    }

    @Test
    fun givenAnswerAtTheEndOfRingingPlusTolerance_thenItStillCountsAndOneSecondLaterItDoesNot() {
        val inTime = MissedCallsHandledElsewhere()
        inTime.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT, null)
        inTime.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 65.seconds, null)
        assertFalse(inTime.tryClaimForPersisting(KEY))

        val late = MissedCallsHandledElsewhere()
        late.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT, null)
        late.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 66.seconds, null)
        assertTrue(late.tryClaimForPersisting(KEY))
    }

    private companion object {
        val CONVERSATION = ConversationId("one-to-one", "wire.com")
        val CALLER = UserId("caller", "wire.com")
        val OTHER_CALLER = UserId("second-caller", "wire.com")
        val SETUP_AT: Instant = Instant.fromEpochMilliseconds(1_700_000_000_250)
        val KEY = MissedCallsHandledElsewhere.CallKey(CONVERSATION, CALLER, SETUP_AT.epochSeconds)
        const val MESSAGE_ID = "missed-call-message"
    }
}
