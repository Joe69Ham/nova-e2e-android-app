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

package com.wire.android.notification

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.os.Build
import com.wire.android.appLogger
import com.wire.android.calling.telecom.NovaTelecom
import com.wire.android.di.KaliumCoreLogic
import com.wire.android.ui.calling.getIncomingCallIntent
import com.wire.android.util.CurrentScreenManager
import com.wire.kalium.logic.CoreLogic
import com.wire.kalium.logic.data.call.CallStatus
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.user.UserId
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.first

/**
 * Design D "Klingeln = Blatt": an incoming call that starts ringing while the app is in the foreground (unlocked,
 * screen on) opens the existing incoming ringing screen directly, as on iOS. Android does not show the full-screen
 * intent of the call notification in that state, only a heads-up bar.
 *
 * Background and locked behaviour stay as they are (full-screen intent, Telecom, notification). The notification
 * stays the only ringer; the ringing screen plays no sound itself, so there is no second ringtone.
 */
@SingleIn(AppScope::class)
class NovaForegroundRinging @Inject constructor(
    context: Context,
    currentScreenManager: CurrentScreenManager,
    @KaliumCoreLogic private val coreLogic: CoreLogic,
) {
    private var environment: NovaForegroundRingEnvironment = AndroidNovaForegroundRingEnvironment(context, currentScreenManager)
    private var launcher: NovaIncomingScreenLauncher = NovaIncomingScreenLauncher { userId, conversationId ->
        context.startActivity(getIncomingCallIntent(context, conversationId, userId))
    }

    internal constructor(
        context: Context,
        currentScreenManager: CurrentScreenManager,
        coreLogic: CoreLogic,
        environment: NovaForegroundRingEnvironment,
        launcher: NovaIncomingScreenLauncher,
    ) : this(context, currentScreenManager, coreLogic) {
        this.environment = environment
        this.launcher = launcher
    }

    private val lock = Any()

    /** Attempts whose ringing screen was opened by this class (bounded, oldest dropped first). */
    private val openedAttempts = LinkedHashSet<String>()

    /** Call key ([NovaTelecom.key]) of the ringing screen this class opened last. */
    private var shownCallKey: String? = null

    /**
     * Called each time the incoming-call notification is posted for a ringing call (also when it is posted again).
     * Opens the ringing screen at most once per ringing attempt. Returns whether it opened the screen now.
     */
    suspend fun maybeOpen(request: NovaForegroundRingRequest): Boolean {
        val callKey = NovaTelecom.key(request.userId.toString(), request.conversationId.toString())
        // Nothing to read for another account or an app in the background: the old path stays untouched.
        if (!request.isCurrentSession || !environment.isAppVisible()) return false

        val calls = runCatching { coreLogic.getSessionScope(request.userId).calls }.getOrNull()
        val info = runCatching { calls?.getNovaCallEndInfo?.invoke(request.conversationId, null) }.getOrNull()
        val activeCalls = runCatching { calls?.observeActiveCalls?.invoke()?.first() }.getOrNull().orEmpty()
        val otherKaliumCall = activeCalls.any { it.conversationId != request.conversationId && it.status in OTHER_CALL_STATUSES }
        val attemptKey = "$callKey|" + (info?.attemptId ?: "occurrence-${request.occurrence}")

        val decision = synchronized(lock) {
            val otherRingingScreen = shownCallKey.let { it != null && it != callKey && it in request.ringingCallKeys() }
            val input = NovaForegroundRingInput(
                isCurrentSession = request.isCurrentSession,
                isAppVisible = environment.isAppVisible(),
                isDeviceLocked = environment.isDeviceLocked(),
                isStillRinging = request.isStillRinging(),
                attemptStatus = info?.callStatus,
                attemptAlreadyOpened = attemptKey in openedAttempts,
                otherCallOngoing = otherKaliumCall || otherRingingScreen || environment.isSystemInCall(),
                wouldNotificationRing = environment.wouldIncomingCallRing(request.channelId),
            )
            novaForegroundRingDecision(input).also { decision ->
                if (decision == NovaForegroundRingDecision.OPEN) {
                    openedAttempts.add(attemptKey)
                    while (openedAttempts.size > MAX_REMEMBERED_ATTEMPTS) openedAttempts.remove(openedAttempts.first())
                    shownCallKey = callKey
                }
            }
        }
        appLogger.i("$TAG: ${decision.name} for conversation ${request.conversationId.toLogString()}")
        if (decision != NovaForegroundRingDecision.OPEN) return false
        return runCatching { launcher.open(request.userId.toString(), request.conversationId.toString()) }
            .onFailure { appLogger.w("$TAG: could not open the ringing screen: ${it.message}") }
            .isSuccess
    }

    companion object {
        private const val TAG = "NovaForegroundRinging"
        internal const val MAX_REMEMBERED_ATTEMPTS = 64

        /** A call of the self user in another conversation (outgoing, answered, running); joinable calls do not count. */
        private val OTHER_CALL_STATUSES = setOf(CallStatus.STARTED, CallStatus.ANSWERED, CallStatus.ESTABLISHED)
    }
}

/** One ringing incoming call, as [CallNotificationManager] posts its notification. */
data class NovaForegroundRingRequest(
    val userId: UserId,
    val conversationId: ConversationId,
    /** The notification manager's id of this ringing occurrence; used when Kalium has no attempt id. */
    val occurrence: Long,
    /** The call belongs to the current session (the same condition as the full-screen intent). */
    val isCurrentSession: Boolean,
    val channelId: String,
    /** The call is still in Wire's incoming list (not answered, declined, missed, muted or ended). */
    val isStillRinging: () -> Boolean,
    /** [NovaTelecom.key] of every call ringing now. */
    val ringingCallKeys: () -> Set<String>,
)

internal fun interface NovaIncomingScreenLauncher {
    fun open(userId: String, conversationId: String)
}

/** The device state the decision reads; an interface so the decision can be tested without Android. */
internal interface NovaForegroundRingEnvironment {
    /** An activity of the app is started and the screen is on. */
    fun isAppVisible(): Boolean
    fun isDeviceLocked(): Boolean

    /** Another (cellular or VoIP) call holds the audio. */
    fun isSystemInCall(): Boolean

    /** The incoming-call notification on [channelId] would make sound (notifications, channel, do not disturb). */
    fun wouldIncomingCallRing(channelId: String): Boolean
}

internal class AndroidNovaForegroundRingEnvironment(
    private val context: Context,
    private val currentScreenManager: CurrentScreenManager,
) : NovaForegroundRingEnvironment {

    override fun isAppVisible(): Boolean = currentScreenManager.isAppVisibleWithScreenOn()

    // Unknown counts as locked: then the full-screen intent stays the only path.
    override fun isDeviceLocked(): Boolean =
        context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked ?: true

    override fun isSystemInCall(): Boolean =
        context.getSystemService(AudioManager::class.java)?.mode.let {
            it == AudioManager.MODE_IN_CALL || it == AudioManager.MODE_IN_COMMUNICATION
        }

    override fun wouldIncomingCallRing(channelId: String): Boolean = runCatching {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        val channel = manager.getNotificationChannel(channelId)
        val policy = manager.notificationPolicy
        // Before Android 9 the senders of calls cannot be read: then priority mode counts as blocking.
        val callsFromAnyone = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && policy != null &&
                (policy.priorityCategories and NotificationManager.Policy.PRIORITY_CATEGORY_CALLS) != 0 &&
                policy.priorityCallSenders == NotificationManager.Policy.PRIORITY_SENDERS_ANY
        novaWouldCallNotificationRing(
            notificationsEnabled = manager.areNotificationsEnabled(),
            channelImportance = channel?.importance,
            channelBypassesDnd = channel?.canBypassDnd() == true,
            interruptionFilter = manager.currentInterruptionFilter,
            dndAllowsCallsFromAnyone = callsFromAnyone,
        )
    }.getOrDefault(false)
}

/**
 * Whether the incoming-call notification would make sound. Do not disturb in priority mode lets it through only if
 * the channel may bypass it or calls from anyone are allowed (the notification carries no contact). Total silence and
 * alarms-only block it. Unknown cases count as silent, so the screen does not open where the notification would not ring.
 */
internal fun novaWouldCallNotificationRing(
    notificationsEnabled: Boolean,
    channelImportance: Int?,
    channelBypassesDnd: Boolean,
    interruptionFilter: Int,
    dndAllowsCallsFromAnyone: Boolean,
): Boolean {
    if (!notificationsEnabled || channelImportance == null || channelImportance < NotificationManager.IMPORTANCE_DEFAULT) {
        return false
    }
    return when (interruptionFilter) {
        NotificationManager.INTERRUPTION_FILTER_ALL,
        NotificationManager.INTERRUPTION_FILTER_UNKNOWN -> true

        NotificationManager.INTERRUPTION_FILTER_PRIORITY -> channelBypassesDnd || dndAllowsCallsFromAnyone
        else -> false
    }
}

internal data class NovaForegroundRingInput(
    val isCurrentSession: Boolean,
    val isAppVisible: Boolean,
    val isDeviceLocked: Boolean,
    val isStillRinging: Boolean,
    /** Kalium's status of the current attempt in that conversation; null if unknown. */
    val attemptStatus: CallStatus?,
    val attemptAlreadyOpened: Boolean,
    val otherCallOngoing: Boolean,
    val wouldNotificationRing: Boolean,
)

internal enum class NovaForegroundRingDecision {
    OPEN,
    OTHER_ACCOUNT,
    NOT_VISIBLE,
    LOCKED,
    NOT_RINGING,
    ALREADY_OPENED,
    OTHER_CALL,
    SILENCED,
}

/** The single decision whether a ringing call opens its ringing screen directly; anything but OPEN keeps the old path. */
internal fun novaForegroundRingDecision(input: NovaForegroundRingInput): NovaForegroundRingDecision = when {
    !input.isCurrentSession -> NovaForegroundRingDecision.OTHER_ACCOUNT
    !input.isAppVisible -> NovaForegroundRingDecision.NOT_VISIBLE
    input.isDeviceLocked -> NovaForegroundRingDecision.LOCKED
    !input.isStillRinging || (input.attemptStatus != null && input.attemptStatus != CallStatus.INCOMING) ->
        NovaForegroundRingDecision.NOT_RINGING

    input.attemptAlreadyOpened -> NovaForegroundRingDecision.ALREADY_OPENED
    input.otherCallOngoing -> NovaForegroundRingDecision.OTHER_CALL
    !input.wouldNotificationRing -> NovaForegroundRingDecision.SILENCED
    else -> NovaForegroundRingDecision.OPEN
}
