/*
 * Wire
 * Copyright (C) 2024 Wire Swiss GmbH
 * Nova E2E changes: Copyright (C) 2026 Avegando AI Labs LLC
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

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.Notification
import android.content.Context
import android.os.Build
import android.service.notification.StatusBarNotification
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationCompat.CallStyle
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import com.wire.android.R
import com.wire.android.feature.notification.R as NR
import com.wire.android.appLogger
import com.wire.android.calling.telecom.NovaTelecom
import com.wire.android.services.recordFcmVisibleNotification
import com.wire.android.di.KaliumCoreLogic
import com.wire.android.di.NoSession
import com.wire.android.notification.NotificationConstants.INCOMING_CALL_ID_PREFIX
import com.wire.android.util.dispatchers.DispatcherProvider
import com.wire.kalium.logic.CoreLogic
import com.wire.kalium.logic.data.call.Call
import com.wire.kalium.logic.data.call.CallStatus
import com.wire.kalium.logic.data.conversation.Conversation
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.id.QualifiedID
import com.wire.kalium.logic.data.id.QualifiedIdMapper
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.session.CurrentSessionResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.launch
import org.jetbrains.annotations.VisibleForTesting
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.SingleIn

@SingleIn(AppScope::class)
@Suppress("TooManyFunctions")
class CallNotificationManager @Inject constructor(
    private val context: Context,
    dispatcherProvider: DispatcherProvider,
    val builder: CallNotificationBuilder,
    @KaliumCoreLogic private val coreLogic: CoreLogic,
    @NoSession private val qualifiedIdMapper: QualifiedIdMapper,
    private val foregroundRinging: NovaForegroundRinging,
) {

    private val notificationManager = NotificationManagerCompat.from(context)
    private val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    private val scope = CoroutineScope(SupervisorJob() + dispatcherProvider.default())
    private data class RingingCall(val occurrence: Long, val data: CallNotificationData)

    private var nextOccurrence = 0L
    private val incomingCallsForUsers = MutableStateFlow<Map<UserId, List<RingingCall>>>(emptyMap())
    private val ringingCallKeys = java.util.concurrent.ConcurrentHashMap<Int, String>()
    private val answeredKeys = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    init {
        scope.launch {
            incomingCallsForUsers
                .debounce { if (it.isEmpty()) 0L else DEBOUNCE_TIME } // debounce to avoid showing and hiding notification too fast
                .map { it.values.flatten() }
                .scan(emptyList<RingingCall>() to emptyList<RingingCall>()) { (previousCalls, _), currentCalls ->
                    currentCalls to (currentCalls - previousCalls.toSet())
                }
                .distinctUntilChanged()
                .collectLatest { (allCurrentCalls, newCalls) ->
                    // remove outdated incoming call notifications
                    hideOutdatedIncomingCallNotifications()
                    // show current incoming call notifications
                    appLogger.i("$TAG: showing ${newCalls.size} new incoming calls (all incoming calls: ${allCurrentCalls.size})")

                    newCalls.forEach(::showIncomingCallNotification)
                }
        }
    }

    @Synchronized
    private fun hideOutdatedIncomingCallNotifications() {
        val currentIncomingCallNotificationIds = incomingCallsForUsers.value.values.flatten().map {
            NotificationConstants.getIncomingCallId(it.data.userId.toString(), it.data.conversationId.toString())
        }.toSet()
        hideIncomingCallNotifications { _, id -> !currentIncomingCallNotificationIds.contains(id) }
        // Nova E2E: auch Anrufe beenden, deren Benachrichtigung noch nicht angezeigt wurde
        ringingCallKeys.keys.filterNot(currentIncomingCallNotificationIds::contains).forEach { id ->
            ringingCallKeys.remove(id)?.let { key ->
                if (!answeredKeys.contains(key)) NovaTelecom.endCall(key)
            }
        }
    }

    @Synchronized
    fun handleIncomingCalls(calls: List<Call>, userId: UserId, userName: String) {
        val previousCalls = incomingCallsForUsers.value[userId].orEmpty().associateBy { it.data.conversationId }
        val currentCalls = calls.map { call ->
            val occurrence = previousCalls[call.conversationId]?.occurrence ?: ++nextOccurrence
            RingingCall(occurrence, CallNotificationData(userId, call, userName))
        }
        incomingCallsForUsers.value = if (currentCalls.isEmpty()) {
            incomingCallsForUsers.value - userId
        } else {
            incomingCallsForUsers.value + (userId to currentCalls)
        }
        val removedConversations = previousCalls.keys - calls.map { it.conversationId }.toSet()
        removedConversations.forEach {
            foregroundRinging.onCallStoppedRinging(userId, it)
            val key = NovaTelecom.key(userId.toString(), it.toString())
            // An answered call is tracked separately until Kalium reports it ended.
            if (!answeredKeys.contains(key)) {
                NovaTelecom.endCall(key)
            }
        }
    }

    private fun hideIncomingCallNotifications(predicate: (tag: String, id: Int) -> Boolean) {
        notificationManager.activeNotifications.filter {
            it.tag?.startsWith(INCOMING_CALL_ID_PREFIX) == true && predicate(it.tag, it.id)
        }.forEach {
            it.hideIncomingCallNotification()
        }
    }

    @Synchronized
    fun hideAllIncomingCallNotificationsForUser(userId: UserId) {
        val userIdString = userId.toString()
        handleIncomingCalls(emptyList(), userId, "")
        hideIncomingCallNotifications { tag, _ -> tag == NotificationConstants.getIncomingCallTag(userIdString) }
        ringingCallKeys.entries.filter { it.value.startsWith("$userIdString|") }.forEach { (id, key) ->
            ringingCallKeys.remove(id)
            if (!answeredKeys.contains(key)) NovaTelecom.endCall(key)
        }
    }

    @Synchronized
    fun hideIncomingCallNotification(userIdString: String, conversationIdString: String) {
        val key = NovaTelecom.key(userIdString, conversationIdString)
        if (!answeredKeys.contains(key)) NovaTelecom.endCall(key)
        cancelIncomingCallNotification(userIdString, conversationIdString)
    }

    @Synchronized
    fun markIncomingCallAnswered(userId: UserId, conversationId: ConversationId) {
        val key = NovaTelecom.key(userId.toString(), conversationId.toString())
        answeredKeys.add(key)
        NovaTelecom.activate(key)
        cancelIncomingCallNotification(userId.toString(), conversationId.toString())
        scope.launch {
            try {
                coreLogic.getSessionScope(userId).calls.observeActiveCalls().first { calls ->
                    calls.none {
                        it.conversationId == conversationId &&
                                (it.status == CallStatus.INCOMING || it.status == CallStatus.ANSWERED ||
                                        it.status == CallStatus.ESTABLISHED)
                    }
                }
            } finally {
                answeredKeys.remove(key)
                NovaTelecom.endCall(key)
            }
        }
    }

    private fun cancelIncomingCallNotification(userId: String, conversationId: String) {
        val id = NotificationConstants.getIncomingCallId(userId, conversationId)
        ringingCallKeys.remove(id)
        notificationManager.cancel(NotificationConstants.getIncomingCallTag(userId), id)
    }

    @Synchronized
    fun hideAllCallNotifications() {
        incomingCallsForUsers.value = emptyMap()
        hideIncomingCallNotifications { _, _ -> true }
        ringingCallKeys.keys.toList().forEach { id -> ringingCallKeys.remove(id)?.let(NovaTelecom::endCall) }
        answeredKeys.toList().forEach { key ->
            answeredKeys.remove(key)
            NovaTelecom.endCall(key)
        }
        notificationManager.cancel(NotificationIds.CALL_OUTGOING_ONGOING_NOTIFICATION_ID.ordinal)
    }

    fun bringBackIncomingCallNotification(userIdString: String, conversationIdString: String) {
        scope.launch {
            val userId = qualifiedIdMapper.fromStringToQualifiedID(userIdString)
            val conversationId = qualifiedIdMapper.fromStringToQualifiedID(conversationIdString)
            incomingCallsForUsers.value[userId]?.firstOrNull { it.data.conversationId == conversationId }
                ?.let(::showIncomingCallNotification)
        }
    }

    private fun StatusBarNotification.hideIncomingCallNotification() {
        appLogger.i("$TAG: hiding incoming call")
        ringingCallKeys.remove(id)?.let { key ->
            if (!answeredKeys.contains(key)) NovaTelecom.endCall(key)
        }
        notificationManager.cancel(tag, id)
    }

    private fun showIncomingCallNotification(call: RingingCall) {
        val data = call.data
        scope.launch {
            appLogger.i(
                "$TAG: showing incoming call notification for user ${data.userId.toLogString()}" +
                        " and conversation ${data.conversationId.toLogString()}"
            )
            val currentSessionId = (coreLogic.getGlobalScope().session.currentSession() as? CurrentSessionResult.Success)?.let {
                if (it.accountInfo.isValid()) it.accountInfo.userId else null
            }

            /**
             * For now only show full screen intent for current session, as if shown for another session it will switch to that
             * session and the user won't know that he/she is receiving a call as a different account.
             * For calls that are not for the current session it will show the notification as a heads up notification.
             * In the future we can implement showing on the incoming call screen as what account the user will answer
             * or even give them the option to change it themselves on that screen.
             */
            reportIncomingCall(call, asFullScreenIntent = currentSessionId == data.userId)
        }
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    private fun reportIncomingCall(call: RingingCall, asFullScreenIntent: Boolean) {
        val data = call.data
        val userId = data.userId.toString()
        val conversationId = data.conversationId.toString()
        val tag = NotificationConstants.getIncomingCallTag(userId)
        val id = NotificationConstants.getIncomingCallId(userId, conversationId)
        val key = NovaTelecom.key(userId, conversationId)
        if (!isStillIncoming(call)) return

        ringingCallKeys[id] = key
        NovaTelecom.reportIncomingCall(
            context,
            key,
            NovaTelecom.IncomingCall(
                displayName = if (novaHideNames(context)) context.getString(R.string.nova_notification_hidden_title)
                else data.conversationName ?: data.callerName ?: data.userName,
                showIncomingCallUi = {
                    if (ringingCallKeys[id] == key && isStillIncoming(call)) {
                        val notification = builder.getIncomingCallNotification(data, asFullScreenIntent)
                        notificationManager.notify(tag, id, notification)
                        recordFcmVisibleNotification(
                            context,
                            NotificationConstants.getIncomingChannelId(data.userId)
                        )
                        openRingingScreenIfInForeground(call, asFullScreenIntent)
                    }
                },
                answer = answerCallPendingIntent(context, conversationId, userId),
                decline = declineCallPendingIntent(context, conversationId, userId),
                hangUp = endOngoingCallPendingIntent(context, conversationId, userId),
            )
        )
    }

    private fun isStillIncoming(call: RingingCall) = call in incomingCallsForUsers.value[call.data.userId].orEmpty()

    /**
     * Nova E2E (Design D "Klingeln = Blatt"): in the foreground Android shows the full-screen intent only as a
     * heads-up bar, so the ringing screen is opened directly, once per ringing attempt. The notification stays.
     */
    private fun openRingingScreenIfInForeground(call: RingingCall, isCurrentSession: Boolean) {
        val data = call.data
        scope.launch {
            foregroundRinging.maybeOpen(
                NovaForegroundRingRequest(
                    userId = data.userId,
                    conversationId = data.conversationId,
                    occurrence = call.occurrence,
                    isCurrentSession = isCurrentSession,
                    channelId = NotificationConstants.getIncomingChannelId(data.userId),
                    isStillRinging = { isStillIncoming(call) },
                    ringingCallKeys = {
                        incomingCallsForUsers.value.values.flatten()
                            .map { NovaTelecom.key(it.data.userId.toString(), it.data.conversationId.toString()) }
                            .toSet()
                    },
                )
            )
        }
    }

    fun areServiceNotificationsEnabled(): Boolean {

        val isBackgroundRestricted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            activityManager.isBackgroundRestricted
        } else {
            false
        }

        return notificationManager.areNotificationsEnabled() && !isBackgroundRestricted
    }

    fun showNotification(id: NotificationIds, notification: Notification) {
        if (notificationManager.areNotificationsEnabled()) {
            notificationManager.notify(id.ordinal, notification)
        }
    }

    companion object {
        private const val TAG = "CallNotificationManager"

        @VisibleForTesting
        internal const val DEBOUNCE_TIME = 200L
    }
}

@SingleIn(AppScope::class)
class CallNotificationBuilder @Inject constructor(
    private val context: Context,
) {

    fun getOutgoingCallNotification(data: CallNotificationData): Notification {
        val userIdString = data.userId.toString()
        val conversationIdString = data.conversationId.toString()
        val channelId = NotificationConstants.getOutgoingChannelId(data.userId)
        val title = getNotificationTitle(data = data, defaultGroupName = R.string.notification_outgoing_call_default_group_name)
        val person = Person.Builder().setName(title).build()

        val notificationBuilder = NotificationCompat.Builder(context, channelId)
        return notificationBuilder
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setSmallIcon(NR.drawable.notification_icon_small)
            .setContentTitle(title)
            .setContentText(context.getString(R.string.notification_outgoing_call_tap_to_return))
            .setSubText(data.userName)
            .setAutoCancel(false)
            .setOngoing(true)
            .setSilent(true)
            .setStyle(
                CallStyle.forOngoingCall(
                    person,
                    endOngoingCallPendingIntent(context, conversationIdString, userIdString)
                )
            )
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(outgoingCallPendingIntent(context, conversationIdString, userIdString))
            .build()
    }

    fun getIncomingCallNotification(data: CallNotificationData, asFullScreenIntent: Boolean): Notification {
        val conversationIdString = data.conversationId.toString()
        val userIdString = data.userId.toString()
        val title = getNotificationTitle(data = data, defaultGroupName = R.string.notification_incoming_call_default_group_name)
        val content = getNotificationBody(data)
        val channelId = NotificationConstants.getIncomingChannelId(data.userId)

        val notification = NotificationCompat.Builder(context, channelId)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setSmallIcon(NR.drawable.notification_icon_small)
            .setContentTitle(title)
            .setContentText(content)
            .setSubText(data.userName)
            .setAutoCancel(true)
            .setOngoing(true)
            .setVibrate(VIBRATE_PATTERN)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(fullScreenIncomingCallPendingIntent(context, conversationIdString, userIdString))
            .let { builder ->
                // CallStyle.forIncomingCall is a second "call" next to the self-managed Connection
                // (Telecom then warns "Answering will end your ongoing call" on the first ring).
                // Full-screen incoming UI + explicit actions are the incoming surface.
                if (asFullScreenIntent) {
                    builder.setFullScreenIntent(
                        fullScreenIncomingCallPendingIntent(context, conversationIdString, userIdString),
                        true
                    )
                }
                builder
                    .addAction(getDeclineCallAction(context, conversationIdString, userIdString))
                    .addAction(getAnswerCallAction(context, conversationIdString, userIdString))
            }
            .build()

        // Added FLAG_INSISTENT so the ringing sound repeats itself until an action is done.
        notification.flags += Notification.FLAG_INSISTENT

        return notification
    }

    fun getOngoingCallNotification(data: CallNotificationData): Notification {
        val channelId = NotificationConstants.ONGOING_CALL_CHANNEL_ID
        val conversationIdString = data.conversationId.toString()
        val userIdString = data.userId.toString()
        val title = getNotificationTitle(data = data, defaultGroupName = R.string.notification_ongoing_call_default_group_name)
        val person = Person.Builder().setName(title).build()

        return NotificationCompat.Builder(context, channelId)
            .setContentTitle(title)
            .setContentText(context.getString(R.string.notification_ongoing_call_content))
            .setSubText(data.userName)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSmallIcon(NR.drawable.notification_icon_small)
            .setAutoCancel(true)
            .setOngoing(true)
            .setUsesChronometer(true)
            .setStyle(
                CallStyle.forOngoingCall(
                    person,
                    endOngoingCallPendingIntent(context, conversationIdString, userIdString)
                )
            )
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openOngoingCallPendingIntent(context, conversationIdString, userIdString))
            .build()
    }

    /**
     * @return placeholder Notification for CallService, that can be shown immediately after starting the Service
     * (e.g. in [android.app.Service.onCreate]). It has no any [NotificationCompat.Action], on click - just opens the app.
     * This notification should be replaced by the user-specific notification (with corresponding [NotificationCompat.Action],
     * [android.content.Intent] and title) once it's possible (e.g. in [android.app.Service.onStartCommand])
     */
    fun getCallServicePlaceholderNotification(): Notification {
        val channelId = NotificationConstants.ONGOING_CALL_CHANNEL_ID
        return NotificationCompat.Builder(context, channelId)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(context.getString(R.string.notification_outgoing_call_tap_to_return))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSmallIcon(NR.drawable.notification_icon_small)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setAutoCancel(false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openAppPendingIntent(context))
            .build()
    }

    // Notifications content
    private fun getNotificationBody(
        data: CallNotificationData,
        @StringRes defaultCallerName: Int = R.string.notification_call_default_caller_name
    ) =
        when {
            novaHideNames(context) -> context.notificationString(R.string.notification_incoming_call_content)
            data.conversationType is Conversation.Type.Group -> {
                val name = data.callerName.orIfNullOrBlank(context.getString(defaultCallerName))
                (data.callerTeamName.takeUnless { it.isNullOrBlank() }?.let { "$name @$it" } ?: name)
                    .let { context.getString(R.string.notification_group_channel_call_content, it) }
            }

            else -> context.notificationString(R.string.notification_incoming_call_content)
        }

    fun getNotificationTitle(
        data: CallNotificationData,
        @StringRes defaultGroupName: Int = R.string.notification_incoming_call_default_group_name,
        @StringRes defaultCallerName: Int = R.string.notification_call_default_caller_name
    ): String =
        if (novaHideNames(context)) context.notificationString(R.string.nova_notification_hidden_title) else when (data.conversationType) {
            is Conversation.Type.Group -> {
                data.conversationName.orIfNullOrBlank(context.getString(defaultGroupName))
            }

            else -> {
                val name = data.callerName.orIfNullOrBlank(context.getString(defaultCallerName))
                data.callerTeamName.takeUnless { it.isNullOrBlank() }?.let { "$name @$it" } ?: name
            }
        }

    companion object {
        private val VIBRATE_PATTERN = longArrayOf(0, 1000, 1000)
    }
}

/** Nova E2E: ohne Nachrichtenvorschau keine Namen in Anruf-Mitteilung und Anruf-Bildschirm des Systems */
private fun novaHideNames(context: android.content.Context): Boolean = !NovaNotificationPreview.isEnabled(context)

private fun String?.orIfNullOrBlank(defaultValue: String): String = takeUnless { it.isNullOrBlank() } ?: defaultValue

data class CallNotificationData(
    val userId: QualifiedID,
    val userName: String,
    val conversationId: ConversationId,
    val conversationName: String?,
    val conversationType: Conversation.Type,
    val callerName: String?,
    val callerTeamName: String?,
    val callStatus: CallStatus
) {
    constructor(userId: UserId, call: Call, userName: String) : this(
        userId,
        userName,
        call.conversationId,
        call.conversationName,
        call.conversationType,
        call.callerName,
        call.callerTeamName,
        call.status
    )
}
