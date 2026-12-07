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
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.togetherWith
import com.wire.android.navigation.style.TransitionAnimationType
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
    fun givenAnOutgoingStartThenAnIncomingCallOfTheSameConversation_whenSwitchingDuringTheAnimation_thenNothingStartsOrAnswers() {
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
        val leavingSlot = requireNotNull(startingCallSlot(outgoing))
        val targetSlot = requireNotNull(startingCallSlot(incoming))

        // Two different AnimatedContent targets: each slot keeps only its own request.
        assertNotEquals(leavingSlot, targetSlot)
        assertEquals("start-1", leavingSlot.requestId)
        assertNull(targetSlot.requestId)
        // The leaving outgoing slot is inactive: no auto-answer, no drawn report.
        assertEquals(false, novaSlotMayAutoAnswer(leavingSlot.shouldAnswerCall, active = false))
        assertEquals(false, novaSlotMayReportDrawn(active = false))
        // The new incoming slot did not ask to answer, so even active it does not answer by itself.
        assertEquals(false, targetSlot.startsOutgoingCall)
        assertEquals(false, novaSlotMayAutoAnswer(targetSlot.shouldAnswerCall, active = true))
        // The type changed, so the original POP_UP animation runs.
        val transform = novaStartingSlotTransform(leavingSlot, targetSlot)
        assertEquals(TransitionAnimationType.POP_UP.enterTransition, transform.targetContentEnter)
        assertEquals(TransitionAnimationType.POP_UP.exitTransition, transform.initialContentExit)
    }

    @Test
    fun givenAnIncomingRequestThatAsksToAnswer_thenOnlyItsActiveSlotAnswers() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>()
        val answering = requireNotNull(
            startingCallSlot(
                requireNotNull(
                    getIncomingCallIntent(context, CONVERSATION_ID, USER_ID, shouldAnswerCall = true)
                        .toCallActivityRequest(CallActivityDestination.STARTING, mapper)
                )
            )
        )

        assertEquals(true, answering.answersAutomatically)
        assertEquals(true, novaSlotMayAutoAnswer(answering.shouldAnswerCall, active = true))
        assertEquals(false, novaSlotMayAutoAnswer(answering.shouldAnswerCall, active = false))
        assertNull(startingCallSlot(baseIntent().toCallActivityRequest(CallActivityDestination.ONGOING, mapper)!!))
    }

    @Test
    fun givenLeavingCallContent_thenItNeverReportsADrawnFrame() {
        assertEquals(false, novaSlotMayReportDrawn(active = false))
        assertEquals(true, novaSlotMayReportDrawn(active = true))
    }

    @Test
    fun givenTheScreenTypeChanges_thenTheTransitionIsTheOriginalPopUp() {
        val original = TransitionAnimationType.POP_UP.enterTransition.togetherWith(TransitionAnimationType.POP_UP.exitTransition)
        val restored = novaStartingCallPopUp()

        assertEquals(original.targetContentEnter, restored.targetContentEnter)
        assertEquals(original.initialContentExit, restored.initialContentExit)
        assertEquals(original.targetContentZIndex, restored.targetContentZIndex)
    }

    @Test
    fun givenANewRequestOfTheSameScreenType_thenItSwitchesWithoutAnimationAsBefore() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>()
        val first = requireNotNull(
            startingCallSlot(
                requireNotNull(
                    getOutgoingCallIntent(context, CONVERSATION_ID, USER_ID, requestId = "start-1")
                        .toCallActivityRequest(CallActivityDestination.STARTING, mapper)
                )
            )
        )
        val second = first.copy(requestId = "start-2")

        val transform = novaStartingSlotTransform(first, second)

        assertEquals(EnterTransition.None, transform.targetContentEnter)
        assertEquals(ExitTransition.None, transform.initialContentExit)
    }

    @Test
    fun novaAutoIncomingIntentIsTheIncomingRouteWithItsReservationAndNoAutoAnswer() {
        val intent = getNovaAutoIncomingCallIntent(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            CONVERSATION_ID,
            USER_ID,
            token = "token-1",
            attemptId = "attempt-1",
        )

        val request = requireNotNull(intent.toCallActivityRequest(CallActivityDestination.STARTING, mapper))
        assertEquals(CallActivityScreen.Starting(StartingCallScreenType.Incoming), request.screen)
        assertEquals(false, request.shouldAnswerCall)
        assertEquals("token-1", intent.getStringExtra(CallActivity.EXTRA_NOVA_AUTO_TOKEN))
        assertEquals("attempt-1", intent.getStringExtra(CallActivity.EXTRA_NOVA_AUTO_ATTEMPT_ID))
        assertEquals(StartingCallActivity::class.java.name, intent.component?.className)
    }

    @Test
    fun novaAutoRingShowsOnlyAConfirmedRingingScreenWithoutAutoAnswer() {
        val incoming = requireNotNull(
            baseIntent().putExtra(CallActivity.EXTRA_SCREEN_TYPE, StartingCallScreenType.Incoming.name)
                .toCallActivityRequest(CallActivityDestination.STARTING, mapper)
        )
        var asked = 0
        val confirm: (Boolean) -> () -> Boolean = { answer -> { asked++; answer } }

        assertEquals(true, incoming.novaMayShowAutoRing(confirm(true)))
        assertEquals(false, incoming.novaMayShowAutoRing(confirm(false)))
        assertEquals(false, incoming.copy(shouldAnswerCall = true).novaMayShowAutoRing(confirm(true)))
        assertEquals(
            false,
            incoming.copy(screen = CallActivityScreen.Starting(StartingCallScreenType.Outgoing)).novaMayShowAutoRing(confirm(true))
        )
        assertEquals(false, incoming.copy(screen = CallActivityScreen.Ongoing).novaMayShowAutoRing(confirm(true)))
        // The reservation is only asked for a ringing screen that does not answer by itself.
        assertEquals(2, asked)
    }

    @Test
    fun novaAutoRingOriginSurvivesRecreationWithoutItsTokenAndMustBeCheckedAgain() {
        val auto = NovaAutoRing(
            userId = mapper.fromStringToQualifiedID(USER_ID),
            conversationId = mapper.fromStringToQualifiedID(CONVERSATION_ID),
            attemptId = "attempt-1",
            token = "token-1",
            verified = true,
        )
        val state = android.os.Bundle().also(auto::writeTo)

        val restored = NovaAutoRing.readFrom(state, mapper)

        assertEquals(auto.copy(token = null, verified = false), restored)
        assertNull(NovaAutoRing.readFrom(android.os.Bundle(), mapper))
        assertNull(NovaAutoRing.readFrom(null, mapper))
    }

    @Test
    fun novaAutoRingMatchesOnlyItsOwnRingingScreen() {
        val incoming = requireNotNull(
            baseIntent().putExtra(CallActivity.EXTRA_SCREEN_TYPE, StartingCallScreenType.Incoming.name)
                .toCallActivityRequest(CallActivityDestination.STARTING, mapper)
        )
        val auto = NovaAutoRing(incoming.userId, incoming.conversationId, attemptId = null, token = null)

        assertEquals(true, auto.matches(incoming))
        assertEquals(false, auto.matches(incoming.copy(screen = CallActivityScreen.Starting(StartingCallScreenType.Outgoing))))
        assertEquals(false, auto.matches(incoming.copy(conversationId = mapper.fromStringToQualifiedID("other@wire.test"))))
        assertEquals(false, auto.matches(incoming.copy(userId = mapper.fromStringToQualifiedID("other-user@wire.test"))))
    }

    @Test
    fun novaAutoRingingScreenIsCaptureProtectedWhateverTheScreenshotSetting() {
        assertEquals(true, novaCaptureProtected(autoRingingShown = true, screenshotSettingEnabled = false))
        assertEquals(true, novaCaptureProtected(autoRingingShown = true, screenshotSettingEnabled = null))
        assertEquals(true, novaCaptureProtected(autoRingingShown = true, screenshotSettingEnabled = true))
        // After the automatic ringing state (answered, declined, closed) the account's setting decides again.
        assertEquals(false, novaCaptureProtected(autoRingingShown = false, screenshotSettingEnabled = false))
        assertEquals(false, novaCaptureProtected(autoRingingShown = false, screenshotSettingEnabled = null))
        assertEquals(true, novaCaptureProtected(autoRingingShown = false, screenshotSettingEnabled = true))
    }

    private fun baseIntent() = Intent()
        .putExtra(CallActivity.EXTRA_USER_ID, USER_ID)
        .putExtra(CallActivity.EXTRA_CONVERSATION_ID, CONVERSATION_ID)

    private companion object {
        const val USER_ID = "user@wire.test"
        const val CONVERSATION_ID = "conversation@wire.test"
    }
}
