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
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT)

        assertNull(tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 8.seconds))

        assertFalse(tracker.tryClaimForPersisting(KEY))
    }

    @Test
    fun givenAnswerOnAnotherClientAfterMissedCallWasStored_thenThatMessageIdIsReturnedOnce() {
        val tracker = MissedCallsHandledElsewhere()
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT)
        assertTrue(tracker.tryClaimForPersisting(KEY))
        assertFalse(tracker.onPersisted(KEY, MESSAGE_ID))

        assertEquals(
            MissedCallsHandledElsewhere.StoredMissedCall(KEY, MESSAGE_ID),
            tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 8.seconds)
        )
        // A second REJECT copy (the other self conversation) must not delete anything again.
        assertNull(tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 8.seconds))
    }

    @Test
    fun givenAnswerWhileMissedCallIsBeingStored_thenOnPersistedAsksToDeleteIt() {
        val tracker = MissedCallsHandledElsewhere()
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT)
        assertTrue(tracker.tryClaimForPersisting(KEY))

        assertNull(tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 8.seconds))

        assertTrue(tracker.onPersisted(KEY, MESSAGE_ID))
    }

    @Test
    fun givenNoAnswerOrReject_thenMissedCallIsClaimed() {
        val tracker = MissedCallsHandledElsewhere()
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT)

        assertTrue(tracker.tryClaimForPersisting(KEY))
    }

    @Test
    fun givenAnswerOutsideTheWindow_thenMissedCallStays() {
        val tracker = MissedCallsHandledElsewhere()
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT)

        tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + MissedCallsHandledElsewhere.ANSWER_WINDOW + 1.seconds)

        assertTrue(tracker.tryClaimForPersisting(KEY))
    }

    @Test
    fun givenAnswerBeforeTheSetup_thenMissedCallStays() {
        val tracker = MissedCallsHandledElsewhere()
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT)

        tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT - 1.milliseconds)

        assertTrue(tracker.tryClaimForPersisting(KEY))
    }

    @Test
    fun givenAnswerInAnotherConversation_thenMissedCallStays() {
        val tracker = MissedCallsHandledElsewhere()
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT)

        tracker.onHandledOnAnotherSelfClient(ConversationId("other", "wire.com"), SETUP_AT + 5.seconds)

        assertTrue(tracker.tryClaimForPersisting(KEY))
    }

    @Test
    fun givenTwoCallsInTheSameConversation_whenOnlyTheSecondIsAnswered_thenTheFirstStaysMissed() {
        val tracker = MissedCallsHandledElsewhere()
        val secondSetup = SETUP_AT + 40.seconds
        val secondKey = KEY.copy(setupEpochSeconds = secondSetup.epochSeconds)
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT)
        tracker.onIncomingSetup(CONVERSATION, CALLER, secondSetup)

        tracker.onHandledOnAnotherSelfClient(CONVERSATION, secondSetup + 5.seconds)

        assertTrue(tracker.tryClaimForPersisting(KEY))
        assertFalse(tracker.tryClaimForPersisting(secondKey))
    }

    @Test
    fun givenAnswerAndMissedReportForAnotherCaller_thenMissedCallStays() {
        val tracker = MissedCallsHandledElsewhere()
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT)
        tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 5.seconds)

        assertTrue(tracker.tryClaimForPersisting(KEY.copy(callerId = UserId("someone-else", "wire.com"))))
    }

    @Test
    fun givenAnswerWithoutAnyKnownSetup_thenNothingIsSuppressed() {
        val tracker = MissedCallsHandledElsewhere()

        assertNull(tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 5.seconds))

        assertTrue(tracker.tryClaimForPersisting(KEY))
    }

    @Test
    fun givenMoreCallsThanTheLimit_thenOnlyTheNewestAreKept() {
        val tracker = MissedCallsHandledElsewhere(maxEntries = 2)
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT)
        tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 1.seconds)
        repeat(3) { index ->
            val time = SETUP_AT + (index + 1).minutes * 10
            tracker.onIncomingSetup(CONVERSATION, CALLER, time)
            tracker.onHandledOnAnotherSelfClient(CONVERSATION, time + 1.seconds)
        }

        // The oldest handled call was evicted, so in doubt it is shown as missed.
        assertTrue(tracker.tryClaimForPersisting(KEY))
    }

    @Test
    fun givenRowAlreadyExisted_whenAnswerArrivesLater_thenNothingIsDeletedAndTheStateEnds() {
        val tracker = MissedCallsHandledElsewhere()
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT)
        assertTrue(tracker.tryClaimForPersisting(KEY))
        tracker.onNotStored(KEY)

        assertNull(tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 8.seconds))
        // The state is final: a repeated report is refused instead of staying half-claimed.
        assertFalse(tracker.tryClaimForPersisting(KEY))
    }

    @Test
    fun givenDuplicateReportAfterThisProcessStoredIt_thenTheStoredIdIsKept() {
        val tracker = MissedCallsHandledElsewhere()
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT)
        assertTrue(tracker.tryClaimForPersisting(KEY))
        assertFalse(tracker.onPersisted(KEY, MESSAGE_ID))
        assertTrue(tracker.tryClaimForPersisting(KEY))
        tracker.onNotStored(KEY)

        assertEquals(
            MissedCallsHandledElsewhere.StoredMissedCall(KEY, MESSAGE_ID),
            tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 8.seconds)
        )
    }

    @Test
    fun givenAnswerAlreadyKnown_whenNotStoredIsReported_thenTheCallStaysHandled() {
        val tracker = MissedCallsHandledElsewhere()
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT)
        tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 8.seconds)

        tracker.onNotStored(KEY)

        assertFalse(tracker.tryClaimForPersisting(KEY))
    }

    @Test
    fun givenTwoCallersWithOneSetupEach_whenTheLaterCallIsAnswered_thenOnlyTheEarlierCallerStaysMissed() {
        val tracker = MissedCallsHandledElsewhere()
        val secondSetup = SETUP_AT + 20.seconds
        val secondKey = MissedCallsHandledElsewhere.CallKey(CONVERSATION, OTHER_CALLER, secondSetup.epochSeconds)
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT)
        tracker.onIncomingSetup(CONVERSATION, OTHER_CALLER, secondSetup)

        tracker.onHandledOnAnotherSelfClient(CONVERSATION, secondSetup + 5.seconds)

        assertTrue(tracker.tryClaimForPersisting(KEY))
        assertFalse(tracker.tryClaimForPersisting(secondKey))
    }

    @Test
    fun givenTwoCallersWithOneSetupEach_whenTheEarlierCallIsAnsweredBeforeTheSecondSetup_thenTheLaterStaysMissed() {
        val tracker = MissedCallsHandledElsewhere()
        val secondSetup = SETUP_AT + 20.seconds
        val secondKey = MissedCallsHandledElsewhere.CallKey(CONVERSATION, OTHER_CALLER, secondSetup.epochSeconds)
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT)
        tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 5.seconds)
        tracker.onIncomingSetup(CONVERSATION, OTHER_CALLER, secondSetup)

        assertFalse(tracker.tryClaimForPersisting(KEY))
        assertTrue(tracker.tryClaimForPersisting(secondKey))
    }

    @Test
    fun givenStoredMissedCallAndARecallWhoseSetupNeverArrived_whenTheRecallIsAnswered_thenTheFirstCallStaysMissed() {
        val tracker = MissedCallsHandledElsewhere()
        // Call A at 0 s is missed and stored. Call B at 60 s never reaches this device; B is answered at 70 s.
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT)
        assertTrue(tracker.tryClaimForPersisting(KEY))
        assertFalse(tracker.onPersisted(KEY, MESSAGE_ID))

        assertNull(tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 70.seconds))
    }

    @Test
    fun givenAnswerAtTheEndOfRingingPlusTolerance_thenItStillCountsAndOneSecondLaterItDoesNot() {
        val inTime = MissedCallsHandledElsewhere()
        inTime.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT)
        inTime.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 65.seconds)
        assertFalse(inTime.tryClaimForPersisting(KEY))

        val late = MissedCallsHandledElsewhere()
        late.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT)
        late.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 66.seconds)
        assertTrue(late.tryClaimForPersisting(KEY))
    }

    @Test
    fun givenAnAnswerElsewhere_thenTheHandledSetupIsTheOneItBelongsTo() {
        val tracker = MissedCallsHandledElsewhere()
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT)
        tracker.onIncomingSetup(CONVERSATION, OTHER_CALLER, SETUP_AT + 20.seconds)

        assertEquals(KEY, tracker.handledSetup(CONVERSATION, SETUP_AT + 8.seconds))
        assertNull(tracker.handledSetup(CONVERSATION, SETUP_AT + MissedCallsHandledElsewhere.ANSWER_WINDOW + 30.seconds))
        assertNull(tracker.handledSetup(ConversationId("other", "wire.com"), SETUP_AT + 8.seconds))
    }

    @Test
    fun givenSetupsFromSeveralCallers_thenTheNewestRecentOneOfTheCallerIsFound() {
        val tracker = MissedCallsHandledElsewhere()
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT)
        tracker.onIncomingSetup(CONVERSATION, OTHER_CALLER, SETUP_AT + 5.seconds)

        assertEquals(KEY, tracker.newestSetupFrom(CONVERSATION, CALLER, SETUP_AT + 10.seconds))
        assertNull(tracker.newestSetupFrom(CONVERSATION, CALLER, SETUP_AT + MissedCallsHandledElsewhere.ANSWER_WINDOW + 1.seconds))
    }

    @Test
    fun givenAnAnswerElsewhere_thenExactlyThatSetupIsHandled() {
        val tracker = MissedCallsHandledElsewhere()
        tracker.onIncomingSetup(CONVERSATION, CALLER, SETUP_AT)
        assertFalse(tracker.isHandled(KEY))

        tracker.onHandledOnAnotherSelfClient(CONVERSATION, SETUP_AT + 8.seconds)

        assertTrue(tracker.isHandled(KEY))
        assertFalse(tracker.isHandled(KEY.copy(setupEpochSeconds = KEY.setupEpochSeconds + 1)))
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
