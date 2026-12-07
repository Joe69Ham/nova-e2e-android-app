/*
 * Wire
 * Copyright (C) 2024 Wire Swiss GmbH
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

import android.content.Context
import android.content.Intent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import com.wire.android.ui.calling.CallActivity.Companion.EXTRA_CONVERSATION_ID
import com.wire.android.ui.calling.CallActivity.Companion.EXTRA_NOVA_AUTO_ATTEMPT_ID
import com.wire.android.ui.calling.CallActivity.Companion.EXTRA_NOVA_AUTO_TOKEN
import com.wire.android.ui.calling.CallActivity.Companion.EXTRA_REQUEST_ID
import com.wire.android.ui.calling.CallActivity.Companion.EXTRA_SCREEN_TYPE
import com.wire.android.ui.calling.CallActivity.Companion.EXTRA_SHOULD_ANSWER_CALL
import com.wire.android.ui.calling.CallActivity.Companion.EXTRA_USER_ID
import com.wire.android.navigation.style.TransitionAnimationType
import com.wire.android.ui.calling.common.LocalNovaCallEndActive
import com.wire.android.ui.calling.incoming.IncomingCallScreen
import com.wire.android.ui.calling.ongoing.getOngoingCallIntent
import com.wire.android.ui.calling.outgoing.OutgoingCallScreen
import java.util.UUID

/**
 * Activity that handles starting call screens, Incoming and Outgoing
 * These type of call steps are one shot disposable screens.
 *
 * This screen is used when the self user starts a call or when the self user receives a call.
 *
 * @see IncomingCallScreen
 * @see OutgoingCallScreen
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalAnimationApi::class)
class StartingCallActivity : CallActivity() {
    override val destination: CallActivityDestination = CallActivityDestination.STARTING

    @Composable
    override fun Content(request: CallActivityRequest) {
        val slot = startingCallSlot(request) ?: return
        // The original switch animation (as before Nova): POP_UP when the screen type changes, none otherwise.
        // The target is the whole immutable request (slot); each slot's content uses only its own slot. A leaving slot
        // (not the target) is inactive: it never creates a view model, starts or answers a call, asks for permissions,
        // registers its end screen or reports drawn content, and its end screen draws only the backdrop.
        AnimatedContent(
            targetState = slot,
            transitionSpec = { novaStartingSlotTransform(initialState, targetState) },
            modifier = Modifier.semantics { testTagsAsResourceId = true },
            label = slot.type.name
        ) { shownSlot ->
            CompositionLocalProvider(LocalNovaCallEndActive provides (transition.targetState == EnterExitState.Visible)) {
                StartingCallSlotContent(shownSlot)
            }
        }
    }

    @Composable
    private fun StartingCallSlotContent(slot: StartingCallSlot) {
        val openOngoingCall: () -> Unit = {
            startActivity(getOngoingCallIntent(this, slot.conversationId.toString(), slot.userId.toString()))
            finishAndRemoveTask()
        }
        when (slot.type) {
            // Only an outgoing slot creates the outgoing view model (which starts the call), keyed by its own request
            // id; a leaving slot only reads the view model it already created.
            StartingCallScreenType.Outgoing ->
                OutgoingCallScreen(conversationId = slot.conversationId, requestId = slot.requestId, onCallAccepted = openOngoingCall)

            StartingCallScreenType.Incoming ->
                IncomingCallScreen(
                    conversationId = slot.conversationId,
                    shouldTryToAnswerCallAutomatically = slot.shouldAnswerCall,
                    onCallAccepted = openOngoingCall,
                )
        }
    }

    override fun onResume() {
        super.onResume()
        proximitySensorManager.registerListener()
        // Nova foreground ringing: a ringing screen in front blocks other automatic ringing screens. One opened by hand
        // counts as shown now; an automatic one only with its drawn ringing content, and it closes under the Nova app
        // lock or the device lock (it never shows over the lock screen).
        val incoming = currentRequest()?.takeIf { it.screen == CallActivityScreen.Starting(StartingCallScreenType.Incoming) }
        val auto = novaAutoRing()?.takeIf { incoming != null && it.matches(incoming) }
        when {
            novaAutoMustCloseOnResume() -> finishAndRemoveTask()
            auto != null -> novaForegroundRinging.onAutoRingingScreenInFront(auto.userId, auto.conversationId)
            incoming != null -> novaForegroundRinging.onRingingScreenShown(incoming.userId, incoming.conversationId)
            else -> novaForegroundRinging.onRingingScreenLeft()
        }
    }

    override fun onPause() {
        super.onPause()
        proximitySensorManager.unRegisterListener()
    }

    override fun onStop() {
        super.onStop()
        novaForegroundRinging.onRingingScreenLeft()
    }

    override fun onDestroy() {
        cleanUpCallingFlags()
        super.onDestroy()
    }
}

/** The original transition of this activity: POP_UP in and out. */
internal fun novaStartingCallPopUp(): ContentTransform =
    TransitionAnimationType.POP_UP.enterTransition.togetherWith(
        TransitionAnimationType.POP_UP.exitTransition
    )

/**
 * As before Nova the content only animated when the screen type changed; a new request of the same type (other
 * conversation or request id) switches at once, as the old single content showed the new request at once.
 */
internal fun novaStartingSlotTransform(initial: StartingCallSlot, target: StartingCallSlot): ContentTransform =
    if (initial.type == target.type) {
        EnterTransition.None togetherWith ExitTransition.None
    } else {
        novaStartingCallPopUp()
    }

fun getOutgoingCallIntent(
    context: Context,
    conversationId: String,
    userId: String,
    /** Set only for a new start (see [newOutgoingCallRequestId]); "return to the call" intents leave it out. */
    requestId: String? = null,
) = Intent(context, StartingCallActivity::class.java).apply {
    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    putExtra(EXTRA_USER_ID, userId)
    putExtra(EXTRA_CONVERSATION_ID, conversationId)
    putExtra(EXTRA_SCREEN_TYPE, StartingCallScreenType.Outgoing.name)
    requestId?.let { putExtra(EXTRA_REQUEST_ID, it) }
}

/** A fresh id for a new outgoing start request. */
fun newOutgoingCallRequestId(): String = UUID.randomUUID().toString()

fun getIncomingCallIntent(
    context: Context,
    conversationId: String,
    userId: String,
    shouldAnswerCall: Boolean = false
) = Intent(context.applicationContext, StartingCallActivity::class.java).apply {
    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
    putExtra(EXTRA_USER_ID, userId)
    putExtra(EXTRA_CONVERSATION_ID, conversationId)
    putExtra(EXTRA_SCREEN_TYPE, StartingCallScreenType.Incoming.name)
    putExtra(EXTRA_SHOULD_ANSWER_CALL, shouldAnswerCall)
}

/**
 * Nova foreground ringing: the incoming ringing screen opened automatically while the app is in front. It carries the
 * reservation [token] and the Kalium attempt it was opened for; the activity checks both before it shows anything.
 */
fun getNovaAutoIncomingCallIntent(
    context: Context,
    conversationId: String,
    userId: String,
    token: String,
    attemptId: String?,
) = getIncomingCallIntent(context, conversationId, userId).apply {
    putExtra(EXTRA_NOVA_AUTO_TOKEN, token)
    attemptId?.let { putExtra(EXTRA_NOVA_AUTO_ATTEMPT_ID, it) }
}
