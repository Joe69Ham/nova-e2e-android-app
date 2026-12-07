/*
 * Wire
 * Copyright (C) 2026 Wire Swiss GmbH
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */
package com.wire.android.ui.calling

import android.app.Application
import android.content.Intent
import com.wire.kalium.logic.data.id.QualifiedIdMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CallActivityRoutingTest {

    private val mapper = QualifiedIdMapper(null)

    @Test
    fun givenValidStartingIntent_whenParsed_thenAllTypedArgumentsAreReturned() {
        val intent = baseIntent()
            .putExtra(CallActivity.EXTRA_SCREEN_TYPE, StartingCallScreenType.Incoming.name)
            .putExtra(CallActivity.EXTRA_SHOULD_ANSWER_CALL, true)

        val request = intent.toCallActivityRequest(CallActivityDestination.STARTING, mapper)

        requireNotNull(request)
        assertEquals(USER_ID, request.userId.toString())
        assertEquals(CONVERSATION_ID, request.conversationId.toString())
        assertEquals(CallActivityScreen.Starting(StartingCallScreenType.Incoming), request.screen)
        assertEquals(true, request.shouldAnswerCall)
    }

    @Test
    fun givenReplacementIntentWithoutUser_whenParsed_thenItIsRejectedAtomically() {
        val intent = Intent()
            .putExtra(CallActivity.EXTRA_CONVERSATION_ID, CONVERSATION_ID)
            .putExtra(CallActivity.EXTRA_SCREEN_TYPE, StartingCallScreenType.Outgoing.name)

        assertNull(intent.toCallActivityRequest(CallActivityDestination.STARTING, mapper))
    }

    @Test
    fun givenStartingIntentWithoutKnownScreen_whenParsed_thenItIsRejected() {
        val intent = baseIntent().putExtra(CallActivity.EXTRA_SCREEN_TYPE, "unknown")

        assertNull(intent.toCallActivityRequest(CallActivityDestination.STARTING, mapper))
    }

    @Test
    fun incomingCallIntentIsANewTaskSoTheLockScreenFullScreenActivityCanTakeInput() {
        val intent = getIncomingCallIntent(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            CONVERSATION_ID,
            USER_ID,
        )
        assertEquals(true, intent.hasExtra(CallActivity.EXTRA_SCREEN_TYPE))
        assertEquals(
            android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_NO_USER_ACTION,
            intent.flags and (android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_NO_USER_ACTION)
        )
        assertEquals(true, CallActivity.isIncomingCallIntent(intent))
    }

    @Test
    fun givenOngoingIntent_whenParsed_thenItDoesNotRequireStartingScreenType() {
        val request = baseIntent().toCallActivityRequest(CallActivityDestination.ONGOING, mapper)

        requireNotNull(request)
        assertEquals(CallActivityScreen.Ongoing, request.screen)
    }

    @Test
    fun givenANewOutgoingStart_whenParsed_thenItCarriesItsOwnRequestId() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>()
        val first = getOutgoingCallIntent(context, CONVERSATION_ID, USER_ID, requestId = newOutgoingCallRequestId())
        val second = getOutgoingCallIntent(context, CONVERSATION_ID, USER_ID, requestId = newOutgoingCallRequestId())

        val firstId = first.toCallActivityRequest(CallActivityDestination.STARTING, mapper)?.requestId
        val secondId = second.toCallActivityRequest(CallActivityDestination.STARTING, mapper)?.requestId

        assertNotNull(firstId)
        assertNotNull(secondId)
        assertNotEquals(firstId, secondId)
    }

    @Test
    fun givenAReturnToTheCallIntent_whenParsed_thenItKeepsTheRequestIdOnScreen() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>()
        val onScreen = getOutgoingCallIntent(context, CONVERSATION_ID, USER_ID, requestId = "start-1")
            .toCallActivityRequest(CallActivityDestination.STARTING, mapper)
        val returning = getOutgoingCallIntent(context, CONVERSATION_ID, USER_ID)
            .toCallActivityRequest(CallActivityDestination.STARTING, mapper)

        requireNotNull(returning)
        assertNull(returning.requestId)
        assertEquals("start-1", returning.keepingRequestIdOf(onScreen).requestId)
        // A new start replaces it; another screen type does not inherit it.
        val newStart = getOutgoingCallIntent(context, CONVERSATION_ID, USER_ID, requestId = "start-2")
            .toCallActivityRequest(CallActivityDestination.STARTING, mapper)
        assertEquals("start-2", requireNotNull(newStart).keepingRequestIdOf(onScreen).requestId)
        val incoming = baseIntent().putExtra(CallActivity.EXTRA_SCREEN_TYPE, StartingCallScreenType.Incoming.name)
            .toCallActivityRequest(CallActivityDestination.STARTING, mapper)
        assertNull(requireNotNull(incoming).keepingRequestIdOf(onScreen).requestId)
    }

    @Test
    fun givenAnOutgoingStartThenAnIncomingCallOfTheSameConversation_whenSwitching_thenNothingStartsOrAnswers() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>()
        val outgoing = requireNotNull(
            getOutgoingCallIntent(context, CONVERSATION_ID, USER_ID, requestId = "start-1")
                .toCallActivityRequest(CallActivityDestination.STARTING, mapper)
        )
        val incoming = requireNotNull(
            getIncomingCallIntent(context, CONVERSATION_ID, USER_ID)
                .toCallActivityRequest(CallActivityDestination.STARTING, mapper)
                ?.keepingRequestIdOf(outgoing)
        )

        val before = composedStartingSlots(outgoing)
        val after = composedStartingSlots(incoming)

        // Exactly one slot per request, made only from that request; the old outgoing slot is not composed any more.
        assertEquals(1, before.size)
        assertEquals(1, after.size)
        assertEquals(true, before.single().startsOutgoingCall)
        assertEquals(false, after.single().startsOutgoingCall)
        assertEquals(false, after.single().answersAutomatically)
        assertNull(after.single().requestId)
        assertNotEquals(before.single(), after.single())
    }

    @Test
    fun givenAnIncomingRequestThatAsksToAnswer_thenOnlyItsOwnSlotAnswers() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>()
        val answering = requireNotNull(
            getIncomingCallIntent(context, CONVERSATION_ID, USER_ID, shouldAnswerCall = true)
                .toCallActivityRequest(CallActivityDestination.STARTING, mapper)
        )
        val outgoing = requireNotNull(
            getOutgoingCallIntent(context, CONVERSATION_ID, USER_ID, requestId = "start-2")
                .toCallActivityRequest(CallActivityDestination.STARTING, mapper)
        )

        assertEquals(true, composedStartingSlots(answering).single().answersAutomatically)
        assertEquals(false, composedStartingSlots(outgoing).single().answersAutomatically)
        assertEquals(emptyList<StartingCallSlot>(), composedStartingSlots(answering.copy(screen = CallActivityScreen.Ongoing)))
    }

    private fun baseIntent() = Intent()
        .putExtra(CallActivity.EXTRA_USER_ID, USER_ID)
        .putExtra(CallActivity.EXTRA_CONVERSATION_ID, CONVERSATION_ID)

    private companion object {
        const val USER_ID = "user@wire.test"
        const val CONVERSATION_ID = "conversation@wire.test"
    }
}
