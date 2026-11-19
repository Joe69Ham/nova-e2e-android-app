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

package com.wire.android.notification

import android.app.Application
import android.app.Notification
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.wire.android.R
import com.wire.kalium.logic.data.call.CallStatus
import com.wire.kalium.logic.data.conversation.Conversation
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.id.QualifiedID
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CallNotificationBuilderTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val builder = CallNotificationBuilder(context)

    // Nova E2E: diese Tests prüfen die Namen bei eingeschalteter Vorschau; ohne Vorschau siehe Test unten
    @org.junit.Before
    fun vorschauAn() = NovaNotificationPreview.setEnabled(context, true)

    @Test
    fun `Nova - without notification preview no caller or group name is shown`() {
        NovaNotificationPreview.setEnabled(context, false)
        val notification = builder.getOngoingCallNotification(
            callNotificationData(conversationType = Conversation.Type.OneOnOne, callerName = "Sarah Miller")
        )
        val titel = notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
        assertEquals(context.getString(R.string.nova_notification_hidden_title), titel)
        org.junit.Assert.assertFalse(notification.extras.toString().contains("Sarah Miller"))
    }

    @Test
    fun `given outgoing group call with blank conversation name when building notification then use default group title`() {
        val notification = builder.getOutgoingCallNotification(
            callNotificationData(conversationName = "", conversationType = Conversation.Type.Group.Regular)
        )

        assertEquals(
            context.getString(R.string.notification_outgoing_call_default_group_name),
            notification.extras.getCharSequence(Notification.EXTRA_TITLE)
        )
    }

    @Test
    fun `given ongoing one to one call with blank caller name when building notification then use default caller title`() {
        val notification = builder.getOngoingCallNotification(
            callNotificationData(conversationType = Conversation.Type.OneOnOne, callerName = "")
        )

        assertEquals(
            context.getString(R.string.notification_call_default_caller_name),
            notification.extras.getCharSequence(Notification.EXTRA_TITLE)
        )
    }

    @Test
    fun `incoming call notification does not use CallStyle which would look like a second Telecom call`() {
        val notification = builder.getIncomingCallNotification(
            callNotificationData(conversationType = Conversation.Type.OneOnOne),
            asFullScreenIntent = true
        )
        assertEquals(null, notification.extras.getParcelable(Notification.EXTRA_CALL_PERSON))
        assertEquals(2, notification.actions?.size)
    }

    @Test
    fun `notification strings follow the device language even when the context is German`() {
        val german = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale.GERMAN) })
        val system = german.withSystemLocale()
        assertEquals("Neue Nachricht", german.getString(R.string.nova_notification_hidden_content))
        assertEquals(
            system.getString(R.string.nova_notification_hidden_content),
            german.notificationString(R.string.nova_notification_hidden_content)
        )
        assertEquals(
            "Nova E²E Dienst wird ausgeführt",
            german.getString(
                R.string.notification_persistent_service_running,
                "Nova E²E",
                german.getString(R.string.settings_service_is_running)
            )
        )
        assertEquals(
            system.getString(
                R.string.notification_persistent_service_running,
                "Nova E²E",
                system.getString(R.string.settings_service_is_running)
            ),
            german.notificationString(
                R.string.notification_persistent_service_running,
                "Nova E²E",
                german.notificationString(R.string.settings_service_is_running)
            )
        )
        val germanCall = CallNotificationBuilder(german).getIncomingCallNotification(
            callNotificationData(conversationType = Conversation.Type.OneOnOne),
            asFullScreenIntent = false
        )
        assertEquals(
            german.notificationString(R.string.notification_incoming_call_content),
            germanCall.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        )
    }

    private fun callNotificationData(
        conversationName: String? = "Conversation name",
        conversationType: Conversation.Type = Conversation.Type.Group.Regular,
        callerName: String? = "Caller name",
    ) = CallNotificationData(
        userId = QualifiedID("user", "example.com"),
        userName = "User name",
        conversationId = ConversationId("conversation", "example.com"),
        conversationName = conversationName,
        conversationType = conversationType,
        callerName = callerName,
        callerTeamName = null,
        callStatus = CallStatus.STARTED
    )
}
