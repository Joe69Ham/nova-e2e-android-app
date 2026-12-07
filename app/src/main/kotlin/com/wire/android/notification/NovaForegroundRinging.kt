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
import android.os.SystemClock
import com.wire.android.appLogger
import com.wire.android.calling.telecom.NovaTelecom
import com.wire.android.di.KaliumCoreLogic
import com.wire.android.ui.calling.NovaAutoRing
import com.wire.android.ui.calling.getNovaAutoIncomingCallIntent
import com.wire.android.ui.home.appLock.LockCodeTimeManager
import com.wire.android.util.CurrentScreenManager
import com.wire.android.util.dispatchers.DispatcherProvider
import com.wire.kalium.logic.CoreLogic
import com.wire.kalium.logic.data.call.CallStatus
import com.wire.kalium.logic.data.id.ConversationId
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.session.CurrentSessionResult
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Design D "Klingeln = Blatt": an incoming call that starts ringing while a Nova window is in front and focused
 * (unlocked, screen on, no picture-in-picture, no multi-window) opens the existing incoming ringing screen directly,
 * as on iOS. Android does not show the full-screen intent of the call notification in that state, only a heads-up bar.
 *
 * Background and locked behaviour stay as they are (full-screen intent, Telecom, notification). The notification
 * stays the only ringer; the ringing screen plays no sound itself, so there is no second ringtone. Every doubt
 * (unknown state, read error, other account) keeps today's behaviour: no automatic opening.
 *
 * One ringing attempt is identified by its conversation plus the notification occurrence and/or Kalium's attempt
 * id; both map to the same record. A start is first only reserved; it counts as opened once a ringing screen for
 * that call is resumed. A reservation is released when the start fails, when the screen drops the intent, or after
 * [RESERVATION_TIMEOUT_MS]. Records are dropped when the call stops ringing.
 */
@SingleIn(AppScope::class)
class NovaForegroundRinging @Inject constructor(
    context: Context,
    currentScreenManager: CurrentScreenManager,
    focusedActivityTracker: NovaFocusedActivityTracker,
    lockCodeTimeManager: Lazy<LockCodeTimeManager>,
    private val dispatcherProvider: DispatcherProvider,
    @KaliumCoreLogic private val coreLogic: CoreLogic,
) {
    private var environment: NovaForegroundRingEnvironment = AndroidNovaForegroundRingEnvironment(
        context, currentScreenManager, focusedActivityTracker, lockCodeTimeManager, coreLogic, dispatcherProvider
    )
    private var launcher: NovaIncomingScreenLauncher = NovaIncomingScreenLauncher { userId, conversationId, token, attemptId ->
        context.startActivity(getNovaAutoIncomingCallIntent(context, conversationId, userId, token, attemptId))
    }

    @Suppress("LongParameterList")
    internal constructor(
        context: Context,
        currentScreenManager: CurrentScreenManager,
        focusedActivityTracker: NovaFocusedActivityTracker,
        lockCodeTimeManager: Lazy<LockCodeTimeManager>,
        dispatcherProvider: DispatcherProvider,
        coreLogic: CoreLogic,
        environment: NovaForegroundRingEnvironment,
        launcher: NovaIncomingScreenLauncher,
    ) : this(context, currentScreenManager, focusedActivityTracker, lockCodeTimeManager, dispatcherProvider, coreLogic) {
        this.environment = environment
        this.launcher = launcher
    }

    private class Attempt(val callKey: String, var occurrence: Long?, var kaliumId: String?) {
        var shown = false
        var reservedToken: String? = null
        var reservedAt = 0L
        var isStillRinging: () -> Boolean = { false }
    }

    private data class KaliumAttempt(val attemptId: String?, val status: CallStatus?)
    private data class Opening(val token: String, val attemptId: String?)

    private val lock = Any()
    private val attempts = ArrayDeque<Attempt>()

    /** Call key of the ringing screen that is resumed right now (opened by this class or by hand); null if none. */
    private var visibleRingingScreen: String? = null

    /**
     * Called each time the incoming-call notification is posted for a ringing call (also when it is posted again).
     * Opens the ringing screen at most once per ringing attempt. Returns whether a start was requested now
     * (startActivity returned without an error); that is no proof of delivery: the screen confirms itself on arrival
     * ([acceptAutoOpen]) and with its first ringing frame ([onAutoRingingFrameShown]), else the reservation expires.
     */
    suspend fun maybeOpen(request: NovaForegroundRingRequest): Boolean {
        // Nothing to read for another account: the old path stays untouched.
        if (!request.isCurrentSession) return false
        val callKey = NovaTelecom.key(request.userId.toString(), request.conversationId.toString())
        val freshAccount = readCurrentAccount()
        val kalium = readKaliumAttempt(request.userId, request.conversationId)
        val otherKaliumCall = hasOtherKaliumCall(request.userId, request.conversationId)

        return withContext(dispatcherProvider.main()) {
            val opening = synchronized(lock) {
                val now = environment.now()
                val attempt = findOrAddAttempt(callKey, request.occurrence, kalium?.attemptId)
                attempt.isStillRinging = request.isStillRinging
                val otherScreenOrStart = attempts.any { it.callKey != callKey && it.isReserved(now) } ||
                        visibleRingingScreen.let { it != null && it != callKey && it in request.ringingCallKeys() }
                val input = NovaForegroundRingInput(
                    isCurrentSession = freshAccount == request.userId && environment.currentAccount() == request.userId,
                    isAppVisible = environment.isAppVisible(),
                    isWindowFocused = environment.isNovaWindowFocused(),
                    isDeviceLocked = environment.isDeviceLocked(),
                    isAppLocked = environment.isNovaAppLocked(),
                    isStateKnown = kalium != null && otherKaliumCall != null,
                    isStillRinging = request.isStillRinging(),
                    attemptStatus = kalium?.status,
                    attemptAlreadyOpened = attempt.shown || attempt.isReserved(now) || visibleRingingScreen == callKey,
                    otherCallOngoing = otherKaliumCall == true || otherScreenOrStart || environment.isCallScreenInFront() ||
                            environment.isSystemInCall() || environment.hasOtherTelecomCall(callKey),
                    wouldNotificationRing = environment.wouldIncomingCallRing(request.channelId),
                )
                val decision = novaForegroundRingDecision(input)
                appLogger.i("$TAG: ${decision.name} for conversation ${request.conversationId.toLogString()}")
                if (decision == NovaForegroundRingDecision.OPEN) {
                    Opening(UUID.randomUUID().toString(), attempt.kaliumId).also {
                        attempt.reservedToken = it.token
                        attempt.reservedAt = now
                    }
                } else {
                    null
                }
            } ?: return@withContext false
            runCatching {
                launcher.open(request.userId.toString(), request.conversationId.toString(), opening.token, opening.attemptId)
            }.onFailure {
                appLogger.w("$TAG: could not open the ringing screen: ${it.message}")
                releaseReservation(opening.token)
            }.isSuccess
        }
    }

    /**
     * The ringing screen received an automatic intent. Only if [token] is a live reservation of exactly this account,
     * conversation and attempt, the account is still the current one, and the attempt still rings, may the screen
     * show it; otherwise the reservation is released and the intent must be dropped before anything is shown or
     * any account is switched. Called on the main thread from onCreate/onNewIntent.
     */
    fun acceptAutoOpen(token: String, userId: UserId, conversationId: ConversationId, attemptId: String?): Boolean {
        val callKey = NovaTelecom.key(userId.toString(), conversationId.toString())
        val kalium = readKaliumAttempt(userId, conversationId)
        val accepted = synchronized(lock) {
            val attempt = attempts.firstOrNull { it.reservedToken == token }
            val valid = attempt != null &&
                    attempt.callKey == callKey &&
                    attempt.isReserved(environment.now()) &&
                    environment.currentAccount() == userId &&
                    !environment.isNovaAppLocked() && !environment.isDeviceLocked() &&
                    kalium != null && kalium.status == CallStatus.INCOMING &&
                    (attemptId == null || kalium.attemptId == attemptId) &&
                    (attempt.kaliumId == null || kalium.attemptId == attempt.kaliumId) &&
                    attempt.isStillRinging()
            if (!valid) attempt?.reservedToken = null
            valid
        }
        if (!accepted) appLogger.i("$TAG: dropped automatic ringing screen for conversation ${conversationId.toLogString()}")
        return accepted
    }

    /**
     * A ringing screen opened by hand (notification tap) is resumed: it is in front, and the attempt ringing now counts
     * as opened, so leaving it never opens it again automatically.
     */
    fun onRingingScreenShown(userId: UserId, conversationId: ConversationId) {
        val callKey = NovaTelecom.key(userId.toString(), conversationId.toString())
        val kalium = readKaliumAttempt(userId, conversationId)
        synchronized(lock) {
            visibleRingingScreen = callKey
            findOrAddAttempt(callKey, null, kalium?.attemptId).apply {
                shown = true
                reservedToken = null
            }
        }
    }

    /** An automatically opened ringing screen is resumed: it is in front (its attempt is confirmed by its first frame). */
    fun onAutoRingingScreenInFront(userId: UserId, conversationId: ConversationId) {
        synchronized(lock) { visibleRingingScreen = NovaTelecom.key(userId.toString(), conversationId.toString()) }
    }

    /**
     * The first frame of an automatically opened ringing screen is drawn: exactly the checked attempt ([auto]'s token,
     * else its Kalium attempt id) counts as opened; a newer attempt of the same conversation stays untouched.
     */
    fun onAutoRingingFrameShown(auto: NovaAutoRing) {
        val callKey = NovaTelecom.key(auto.userId.toString(), auto.conversationId.toString())
        synchronized(lock) {
            val attempt = auto.token?.let { token -> attempts.firstOrNull { it.reservedToken == token } }
                ?: auto.attemptId?.let { id -> attempts.firstOrNull { it.callKey == callKey && it.kaliumId == id } }
                ?: Attempt(callKey, null, auto.attemptId).also { attempts.addLast(it) }
            attempt.shown = true
            attempt.reservedToken = null
        }
    }

    /**
     * The check right before an automatically opened ringing screen shows anything (also after the activity was
     * recreated). It must still be exactly the checked attempt of the current account, ringing, with no Nova app lock
     * and no device lock, and a fresh start must still hold its reservation ([RESERVATION_TIMEOUT_MS]). On the first
     * show also: the notification would ring and no other call. On false the screen finishes without content and the
     * reservation is released.
     */
    suspend fun verifyAutoBeforeShowing(auto: NovaAutoRing, firstShow: Boolean): Boolean {
        val callKey = NovaTelecom.key(auto.userId.toString(), auto.conversationId.toString())
        val freshAccount = readCurrentAccount()
        val kalium = readKaliumAttempt(auto.userId, auto.conversationId)
        val otherKaliumCall = if (firstShow) hasOtherKaliumCall(auto.userId, auto.conversationId) else false
        val verified = withContext(dispatcherProvider.main()) {
            synchronized(lock) {
                val attempt = auto.token?.let { token -> attempts.firstOrNull { it.reservedToken == token } }
                val stillRinging = if (auto.token != null) attempt?.isStillRinging?.invoke() == true else true
                val reservationValid = auto.token == null || attempt?.isReserved(environment.now()) == true
                val reasons = novaAutoShowBlockers(
                    NovaAutoShowState(
                        isCurrentAccount = freshAccount == auto.userId && environment.currentAccount() == auto.userId,
                        isAppLocked = environment.isNovaAppLocked(),
                        isDeviceLocked = environment.isDeviceLocked(),
                        isReservationValid = reservationValid,
                        isSameAttemptRinging = stillRinging && kalium != null && kalium.status == CallStatus.INCOMING &&
                                (auto.attemptId == null || kalium.attemptId == auto.attemptId),
                        isSilenced = firstShow &&
                                !environment.wouldIncomingCallRing(NotificationConstants.getIncomingChannelId(auto.userId)),
                        hasOtherCall = firstShow && (otherKaliumCall != false || environment.isSystemInCall() ||
                                environment.hasOtherTelecomCall(callKey)),
                    )
                )
                if (reasons.isNotEmpty()) {
                    attempt?.reservedToken = null
                    appLogger.i("$TAG: automatic ringing screen closed before showing: ${reasons.joinToString()}")
                }
                reasons.isEmpty()
            }
        }
        return verified
    }

    /** Returns once the current account is not [userId] any more (or cannot be read): the automatic screen closes. */
    @Suppress("TooGenericExceptionCaught")
    suspend fun awaitAccountChange(userId: UserId) {
        try {
            coreLogic.getGlobalScope().session.currentSessionFlow().first { result ->
                (result as? CurrentSessionResult.Success)?.accountInfo?.takeIf { it.isValid() }?.userId != userId
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            appLogger.w("$TAG: current account unknown, closing the automatic ringing screen: ${error.message}")
        }
    }

    /** The Nova app lock is active or its screen is in front (main thread). */
    fun isNovaAppLocked(): Boolean = environment.isNovaAppLocked()

    /** The device keyguard is shown (unknown counts as locked). */
    fun isDeviceLocked(): Boolean = environment.isDeviceLocked()

    /** How long the start reservation [token] stays valid; null if it is not (or no longer) reserved. */
    fun reservationRemainingMs(token: String): Long? = synchronized(lock) {
        val now = environment.now()
        attempts.firstOrNull { it.reservedToken == token }?.takeIf { it.isReserved(now) }
            ?.let { it.reservedAt + RESERVATION_TIMEOUT_MS - now }
    }

    /** No ringing screen is in front any more (left, stopped, or the call screen shows something else). */
    fun onRingingScreenLeft() {
        synchronized(lock) { visibleRingingScreen = null }
    }

    /** The call left Wire's incoming list (answered, declined, missed, ended): forget its attempts. */
    fun onCallStoppedRinging(userId: UserId, conversationId: ConversationId) {
        val callKey = NovaTelecom.key(userId.toString(), conversationId.toString())
        synchronized(lock) { attempts.removeAll { it.callKey == callKey } }
    }

    private fun releaseReservation(token: String) = synchronized(lock) {
        attempts.firstOrNull { it.reservedToken == token }?.reservedToken = null
    }

    private fun Attempt.isReserved(now: Long) = reservedToken != null && now - reservedAt in 0..RESERVATION_TIMEOUT_MS

    /** The record of this attempt: the same conversation and the same occurrence or Kalium id (a missing id matches). */
    private fun findOrAddAttempt(callKey: String, occurrence: Long?, kaliumId: String?): Attempt {
        val found = attempts.firstOrNull { it.callKey == callKey && it.isSameAttempt(occurrence, kaliumId) }
        if (found != null) {
            if (found.occurrence == null) found.occurrence = occurrence
            if (found.kaliumId == null) found.kaliumId = kaliumId
            return found
        }
        return Attempt(callKey, occurrence, kaliumId).also {
            attempts.addLast(it)
            while (attempts.size > MAX_REMEMBERED_ATTEMPTS) attempts.removeFirst()
        }
    }

    private fun Attempt.isSameAttempt(otherOccurrence: Long?, otherKaliumId: String?): Boolean = when {
        kaliumId != null && otherKaliumId != null -> kaliumId == otherKaliumId
        occurrence != null && otherOccurrence != null -> occurrence == otherOccurrence
        else -> true
    }

    private suspend fun readCurrentAccount(): UserId? = runCatching {
        (coreLogic.getGlobalScope().session.currentSession() as? CurrentSessionResult.Success)
            ?.accountInfo?.takeIf { it.isValid() }?.userId
    }.getOrNull()

    /** Kalium's current attempt in that conversation; null on a read error. */
    private fun readKaliumAttempt(userId: UserId, conversationId: ConversationId): KaliumAttempt? = runCatching {
        coreLogic.getSessionScope(userId).calls.getNovaCallEndInfo(conversationId, null)
            .let { KaliumAttempt(it?.attemptId, it?.callStatus) }
    }.getOrNull()

    /**
     * A call of the self user (outgoing, answered, running) on any account other than this call (compared by account
     * and conversation: the same conversation on another account is another call); null on a read error.
     */
    private suspend fun hasOtherKaliumCall(userId: UserId, conversationId: ConversationId): Boolean? = runCatching {
        coreLogic.getGlobalScope().observeValidAccounts().first().any { (selfUser, _) ->
            coreLogic.getSessionScope(selfUser.id).calls.observeActiveCalls().first().any {
                (selfUser.id != userId || it.conversationId != conversationId) && it.status in OTHER_CALL_STATUSES
            }
        }
    }.getOrNull()

    companion object {
        private const val TAG = "NovaForegroundRinging"
        internal const val MAX_REMEMBERED_ATTEMPTS = 64
        internal const val RESERVATION_TIMEOUT_MS = 5_000L

        /** A call of the self user (outgoing, answered, running); joinable calls (STILL_ONGOING) do not count. */
        private val OTHER_CALL_STATUSES = setOf(CallStatus.STARTED, CallStatus.ANSWERED, CallStatus.ESTABLISHED)
    }
}

/** One ringing incoming call, as [CallNotificationManager] posts its notification. */
data class NovaForegroundRingRequest(
    val userId: UserId,
    val conversationId: ConversationId,
    /** The notification manager's id of this ringing occurrence. */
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
    fun open(userId: String, conversationId: String, token: String, attemptId: String?)
}

/** The device state the decision reads; an interface so the decision can be tested without Android. Main thread. */
internal interface NovaForegroundRingEnvironment {
    /** An activity of the app is started and the screen is on. */
    fun isAppVisible(): Boolean

    /** A Nova activity is resumed with window focus, not in picture-in-picture or multi-window. */
    fun isNovaWindowFocused(): Boolean

    /** The resumed Nova activity is a call screen (ringing, outgoing, ongoing, end screen). */
    fun isCallScreenInFront(): Boolean
    fun isDeviceLocked(): Boolean

    /** The Nova app lock (PIN) is active, or its screen is the resumed activity. */
    fun isNovaAppLocked(): Boolean

    /** Another (cellular or VoIP) call holds the audio. */
    fun isSystemInCall(): Boolean

    /** Telecom knows another live call of this app, or refused this ring. */
    fun hasOtherTelecomCall(callKey: String): Boolean

    /** The incoming-call notification on [channelId] would make sound (notifications, channel, ringer, do not disturb). */
    fun wouldIncomingCallRing(channelId: String): Boolean

    /** The current, valid account as last reported by Kalium; null while unknown. */
    fun currentAccount(): UserId?
    fun now(): Long
}

internal class AndroidNovaForegroundRingEnvironment(
    private val context: Context,
    private val currentScreenManager: CurrentScreenManager,
    private val focusedActivityTracker: NovaFocusedActivityTracker,
    private val lockCodeTimeManager: Lazy<LockCodeTimeManager>,
    coreLogic: CoreLogic,
    dispatcherProvider: DispatcherProvider,
) : NovaForegroundRingEnvironment {

    @Volatile
    private var currentAccount: UserId? = null

    init {
        CoroutineScope(SupervisorJob() + dispatcherProvider.default()).launch {
            runCatching {
                coreLogic.getGlobalScope().session.currentSessionFlow().collect { result ->
                    currentAccount = (result as? CurrentSessionResult.Success)?.accountInfo
                        ?.takeIf { it.isValid() }?.userId
                }
            }.onFailure {
                currentAccount = null
                appLogger.w("NovaForegroundRinging: current account unknown: ${it.message}")
            }
        }
    }

    override fun isAppVisible(): Boolean = currentScreenManager.isAppVisibleWithScreenOn()
    override fun isNovaWindowFocused(): Boolean = focusedActivityTracker.isNovaWindowFocused()
    override fun isCallScreenInFront(): Boolean = focusedActivityTracker.isCallScreenInFront()

    // Unknown counts as locked: then the full-screen intent stays the only path.
    override fun isDeviceLocked(): Boolean =
        context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked ?: true

    // Unknown counts as in a call.
    override fun isSystemInCall(): Boolean =
        context.getSystemService(AudioManager::class.java)?.mode.let {
            it == null || it == AudioManager.MODE_IN_CALL || it == AudioManager.MODE_IN_COMMUNICATION
        }

    override fun hasOtherTelecomCall(callKey: String): Boolean = NovaTelecom.hasOtherCall(callKey)

    // Unknown counts as locked.
    override fun isNovaAppLocked(): Boolean =
        runCatching { lockCodeTimeManager.value.isAppLocked() }.getOrDefault(true) || focusedActivityTracker.isAppLockInFront()

    override fun wouldIncomingCallRing(channelId: String): Boolean = runCatching {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        val audio = context.getSystemService(AudioManager::class.java) ?: return false
        val channel = manager.getNotificationChannel(channelId) ?: return false
        // Before Android 9 a channel group cannot be blocked on its own.
        val groupBlocked = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                channel.group?.let { manager.getNotificationChannelGroup(it)?.isBlocked } == true
        // The effective policy (user and app rules together) where Android provides it.
        val policy = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            manager.consolidatedNotificationPolicy
        } else {
            manager.notificationPolicy
        }
        val stream = channel.audioAttributes?.volumeControlStream ?: AudioManager.STREAM_RING
        novaWouldCallNotificationRing(
            NovaRingState(
                notificationsEnabled = manager.areNotificationsEnabled(),
                channelImportance = channel.importance,
                channelHasSound = channel.sound != null,
                channelGroupBlocked = groupBlocked,
                ringerMode = audio.ringerMode,
                streamVolume = audio.getStreamVolume(stream),
                channelBypassesDnd = channel.canBypassDnd(),
                interruptionFilter = manager.currentInterruptionFilter,
                dndAllowsCallsFromAnyone = policy != null &&
                        (policy.priorityCategories and NotificationManager.Policy.PRIORITY_CATEGORY_CALLS) != 0 &&
                        policy.priorityCallSenders == NotificationManager.Policy.PRIORITY_SENDERS_ANY,
            )
        )
    }.getOrDefault(false)

    override fun currentAccount(): UserId? = currentAccount
    override fun now(): Long = SystemClock.elapsedRealtime()
}

/** What decides whether the call notification makes sound. */
internal data class NovaRingState(
    val notificationsEnabled: Boolean,
    val channelImportance: Int,
    val channelHasSound: Boolean,
    val channelGroupBlocked: Boolean,
    val ringerMode: Int,
    val streamVolume: Int,
    val channelBypassesDnd: Boolean,
    val interruptionFilter: Int,
    val dndAllowsCallsFromAnyone: Boolean,
)

/**
 * Whether the incoming-call notification would make sound: notifications on, channel group not blocked, channel at
 * least default importance with a sound, ringer normal (not silent, not vibrate), volume above zero, and do not
 * disturb lets it through (off; or priority with channel bypass or calls from anyone, as the notification carries
 * no contact). Total silence, alarms only and an unknown filter count as silent: then the screen does not open.
 */
internal fun novaWouldCallNotificationRing(state: NovaRingState): Boolean = with(state) {
    val audible = notificationsEnabled && !channelGroupBlocked &&
            channelImportance >= NotificationManager.IMPORTANCE_DEFAULT && channelHasSound &&
            ringerMode == AudioManager.RINGER_MODE_NORMAL && streamVolume > 0
    audible && when (interruptionFilter) {
        NotificationManager.INTERRUPTION_FILTER_ALL -> true
        NotificationManager.INTERRUPTION_FILTER_PRIORITY -> channelBypassesDnd || dndAllowsCallsFromAnyone
        else -> false
    }
}

internal data class NovaForegroundRingInput(
    val isCurrentSession: Boolean,
    val isAppVisible: Boolean,
    val isWindowFocused: Boolean,
    val isDeviceLocked: Boolean,
    /** The Nova app lock (PIN) is active or its screen is in front. */
    val isAppLocked: Boolean,
    /** Kalium's attempt and the other calls could be read. */
    val isStateKnown: Boolean,
    val isStillRinging: Boolean,
    /** Kalium's status of the current attempt in that conversation; null if Kalium has no entry. */
    val attemptStatus: CallStatus?,
    val attemptAlreadyOpened: Boolean,
    val otherCallOngoing: Boolean,
    val wouldNotificationRing: Boolean,
)

internal enum class NovaForegroundRingDecision {
    OPEN,
    OTHER_ACCOUNT,
    NOT_VISIBLE,
    NOT_FOCUSED,
    LOCKED,
    APP_LOCKED,
    UNKNOWN_STATE,
    NOT_RINGING,
    ALREADY_OPENED,
    OTHER_CALL,
    SILENCED,
}

/** The single decision whether a ringing call opens its ringing screen directly; anything but OPEN keeps the old path. */
internal fun novaForegroundRingDecision(input: NovaForegroundRingInput): NovaForegroundRingDecision = when {
    !input.isCurrentSession -> NovaForegroundRingDecision.OTHER_ACCOUNT
    !input.isAppVisible -> NovaForegroundRingDecision.NOT_VISIBLE
    !input.isWindowFocused -> NovaForegroundRingDecision.NOT_FOCUSED
    input.isDeviceLocked -> NovaForegroundRingDecision.LOCKED
    input.isAppLocked -> NovaForegroundRingDecision.APP_LOCKED
    !input.isStateKnown -> NovaForegroundRingDecision.UNKNOWN_STATE
    !input.isStillRinging || input.attemptStatus != CallStatus.INCOMING -> NovaForegroundRingDecision.NOT_RINGING
    input.attemptAlreadyOpened -> NovaForegroundRingDecision.ALREADY_OPENED
    input.otherCallOngoing -> NovaForegroundRingDecision.OTHER_CALL
    !input.wouldNotificationRing -> NovaForegroundRingDecision.SILENCED
    else -> NovaForegroundRingDecision.OPEN
}

/** What the check right before an automatic ringing screen shows reads. */
internal data class NovaAutoShowState(
    val isCurrentAccount: Boolean,
    val isAppLocked: Boolean,
    val isDeviceLocked: Boolean,
    /** A fresh start still holds its reservation (always true after recreation). */
    val isReservationValid: Boolean,
    val isSameAttemptRinging: Boolean,
    val isSilenced: Boolean,
    val hasOtherCall: Boolean,
)

/** Why an automatic ringing screen must not show (empty: it may show). */
internal fun novaAutoShowBlockers(state: NovaAutoShowState): List<String> = buildList {
    if (!state.isCurrentAccount) add("OTHER_ACCOUNT")
    if (state.isAppLocked) add("APP_LOCKED")
    if (state.isDeviceLocked) add("LOCKED")
    if (!state.isReservationValid) add("EXPIRED")
    if (!state.isSameAttemptRinging) add("NOT_RINGING")
    if (state.isSilenced) add("SILENCED")
    if (state.hasOtherCall) add("OTHER_CALL")
}
