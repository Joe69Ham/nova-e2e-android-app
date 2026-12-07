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
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import com.wire.android.ui.calling.CallActivity.Companion.EXTRA_CONVERSATION_ID
import com.wire.android.ui.calling.CallActivity.Companion.EXTRA_REQUEST_ID
import com.wire.android.ui.calling.CallActivity.Companion.EXTRA_SCREEN_TYPE
import com.wire.android.ui.calling.CallActivity.Companion.EXTRA_SHOULD_ANSWER_CALL
import com.wire.android.ui.calling.CallActivity.Companion.EXTRA_USER_ID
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
@OptIn(ExperimentalComposeUiApi::class)
class StartingCallActivity : CallActivity() {
    override val destination: CallActivityDestination = CallActivityDestination.STARTING

    @Composable
    override fun Content(request: CallActivityRequest) {
        // No animated switch (Codex R4): content that is leaving must never create a view model, start or answer a
        // call, or show personal data. Each slot is keyed by and uses only the immutable request it was made for,
        // so a new request replaces the old slot at once, and exactly one slot is ever composed.
        Box(modifier = Modifier.semantics { testTagsAsResourceId = true }) {
            composedStartingSlots(request).forEach { slot ->
                key(slot) {
                    StartingCallSlotContent(slot)
                }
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
            // Only an outgoing slot creates the outgoing view model (which starts the call); its own request id
            // keeps a new start apart from an older attempt.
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
    }

    override fun onPause() {
        super.onPause()
        proximitySensorManager.unRegisterListener()
    }

    override fun onDestroy() {
        cleanUpCallingFlags()
        super.onDestroy()
    }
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
