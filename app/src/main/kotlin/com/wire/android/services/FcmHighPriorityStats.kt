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
package com.wire.android.services

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import com.wire.android.appLogger
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * Zählt auf dem Gerät, wie viele FCM-Wecksignale mit Original-Priorität HIGH
 * innerhalb von [WINDOW_MS] keine sichtbare Benachrichtigung bekommen.
 *
 * Eine sichtbare Benachrichtigung schließt nur das älteste noch offene
 * HIGH-Signal, und jedes Signal höchstens einmal. Weitere offene Signale
 * bleiben offen. Ohne Benachrichtigung bis zum Fensterende zählt es als "ohne".
 *
 * Das Fenster misst [SystemClock.elapsedRealtime], nicht die Wanduhr.
 * Eine Änderung der Uhrzeit verschiebt es nicht. Weil elapsedRealtime mit
 * dem Boot neu beginnt, gilt ein gespeicherter Zeitpunkt nur zusammen mit
 * einem [Settings.Global.BOOT_COUNT] größer als 0. 0, auch nach einem
 * Lesefehler, gilt als unbekannt: offene Zeitpunkte werden nicht
 * übernommen, sondern als "ohne" verbucht. Ein Zeitpunkt nach jetzt
 * gilt als abgelaufen.
 *
 * Dauerhaft liegen die vier Zähler, die Boot-Kennung und höchstens [MAX_OPEN]
 * offene Zeitpunkte in denselben SharedPreferences. Nur Zahlen, keine Kennung,
 * kein Name, kein Inhalt. Nichts verlässt das Gerät.
 *
 * Es gibt keinen Timer. Abgelaufene Signale werden beim nächsten
 * [onWakeSignal], [onVisibleNotification], [snapshot] oder der Logzeile
 * zuerst als "ohne" verbucht. Ein Ablauf ohne solchen Folgeaufruf bleibt
 * offen, bis eine dieser Stellen läuft.
 */
internal class FcmHighPriorityStats(
    private val clock: FcmMonotonicClock,
    private val store: FcmHighPriorityStatsStore,
    private val bootCount: FcmBootCount = FcmBootCount { 0 },
    private val windowMs: Long = WINDOW_MS,
    private val logEvery: Long = LOG_EVERY,
    private val log: (String) -> Unit = { line -> appLogger.i(line, tag = LOG_TAG) },
) {
    private val pendingWakeAt = ArrayDeque<Long>()
    private var counters: FcmHighPriorityCounters

    init {
        val stored = store.read()
        val now = clock.now()
        val boot = bootCount.current()
        val kept = ArrayDeque<Long>()
        var dropped = 0L
        if (boot > 0 && stored.bootCount == boot) {
            for (at in stored.openWakeElapsed) {
                if (isOpenWakeExpired(at, now, windowMs)) dropped++ else kept.addLast(at)
            }
        } else {
            dropped += stored.openWakeElapsed.size.toLong()
        }
        val unfinished = (
            stored.counters.high - stored.counters.withNotification - stored.counters.withoutNotification
            ).coerceAtLeast(0L)
        val untracked = (unfinished - stored.openWakeElapsed.size.toLong()).coerceAtLeast(0L)
        while (kept.size > MAX_OPEN) {
            kept.removeFirst()
            dropped++
        }
        pendingWakeAt.addAll(kept)
        counters = stored.counters.copy(
            withoutNotification = stored.counters.withoutNotification + dropped + untracked
        )
        if (
            dropped + untracked > 0L ||
            stored.bootCount != boot ||
            stored.openWakeElapsed != pendingWakeAt.toList()
        ) {
            persist()
        }
    }

    fun onWakeSignal(priority: FcmOriginalPriority) {
        synchronized(this) {
            val expired = dropExpired()
            when (priority) {
                FcmOriginalPriority.HIGH -> {
                    pendingWakeAt.addLast(clock.now())
                    val overflow = trimToCap()
                    counters = counters.copy(
                        high = counters.high + 1,
                        withoutNotification = counters.withoutNotification + expired + overflow,
                    )
                    persist()
                    if (counters.high % logEvery == 0L) log(logLine())
                }
                FcmOriginalPriority.NORMAL -> {
                    counters = counters.copy(
                        normal = counters.normal + 1,
                        withoutNotification = counters.withoutNotification + expired,
                    )
                    persist()
                }
                FcmOriginalPriority.OTHER -> persistExpired(expired)
            }
        }
    }

    /** Schließt nur das älteste offene HIGH-Signal. */
    fun onVisibleNotification() {
        synchronized(this) {
            val expired = dropExpired()
            if (pendingWakeAt.removeFirstOrNull() == null) {
                persistExpired(expired)
                return
            }
            counters = counters.copy(
                withNotification = counters.withNotification + 1,
                withoutNotification = counters.withoutNotification + expired,
            )
            persist()
        }
    }

    fun snapshot(): FcmHighPriorityCounters {
        synchronized(this) {
            persistExpired(dropExpired())
            return counters
        }
    }

    private fun persist() {
        store.write(
            FcmHighPrioritySnapshot(
                counters = counters,
                bootCount = bootCount.current(),
                openWakeElapsed = pendingWakeAt.toList()
            )
        )
    }

    private fun persistExpired(expired: Long) {
        if (expired == 0L) return
        counters = counters.copy(withoutNotification = counters.withoutNotification + expired)
        persist()
    }

    /** Entfernt abgelaufene Wecksignale. Der Zähler steigt erst in [persistExpired]. */
    private fun dropExpired(): Long {
        val now = clock.now()
        val kept = ArrayDeque<Long>()
        var expired = 0L
        while (pendingWakeAt.isNotEmpty()) {
            val at = pendingWakeAt.removeFirst()
            if (isOpenWakeExpired(at, now, windowMs)) expired++ else kept.addLast(at)
        }
        pendingWakeAt.addAll(kept)
        return expired
    }

    /** Einträge über [MAX_OPEN] zählen als "ohne", damit die Liste nicht wächst. */
    private fun trimToCap(): Long {
        var dropped = 0L
        while (pendingWakeAt.size > MAX_OPEN) {
            pendingWakeAt.removeFirst()
            dropped++
        }
        return dropped
    }

    private fun logLine(): String {
        val percent = if (counters.high == 0L) 0L else counters.withoutNotification * PERCENT_SCALE / counters.high
        return "high=${counters.high} with=${counters.withNotification} " +
            "without=${counters.withoutNotification} normal=${counters.normal} " +
            "open=${pendingWakeAt.size} withoutPct=$percent"
    }

    internal companion object {
        const val WINDOW_MS = 60_000L
        const val LOG_EVERY = 20L
        const val MAX_OPEN = 50
        const val LOG_TAG = "NovaFcmStats"
        private const val PERCENT_SCALE = 100L
    }
}

/** Milliseconds since boot. Production uses [ElapsedRealtimeClock], not the wall clock. */
internal fun interface FcmMonotonicClock {
    fun now(): Long
}

internal object ElapsedRealtimeClock : FcmMonotonicClock {
    override fun now(): Long = SystemClock.elapsedRealtime()
}

/** [Settings.Global.BOOT_COUNT]. Tests pass a fixed value. 0 means unknown. */
internal fun interface FcmBootCount {
    fun current(): Int
}

/**
 * [Settings.Global.BOOT_COUNT]. A missing value or a failed read is 0.
 * [FcmHighPriorityStats] does not restore open timestamps for 0.
 */
internal class SettingsGlobalBootCount(
    context: Context
) : FcmBootCount {
    private val appContext = context.applicationContext

    override fun current(): Int = runCatching {
        Settings.Global.getInt(appContext.contentResolver, Settings.Global.BOOT_COUNT, 0)
    }.getOrDefault(0)
}

/** A stamp ahead of [now], or older than [windowMs], is no longer open. Age equal to the window stays open. */
internal fun isOpenWakeExpired(at: Long, now: Long, windowMs: Long): Boolean =
    at > now || at < now - windowMs

internal enum class FcmOriginalPriority {
    HIGH,
    NORMAL,
    OTHER,
}

/**
 * Vier Zähler, die Boot-Kennung und die offenen elapsedRealtime-Zeitpunkte.
 * Nur Zahlen.
 */
internal interface FcmHighPriorityStatsStore {
    fun read(): FcmHighPrioritySnapshot
    fun write(snapshot: FcmHighPrioritySnapshot)
}

internal data class FcmHighPrioritySnapshot(
    val counters: FcmHighPriorityCounters = FcmHighPriorityCounters(),
    val bootCount: Int = 0,
    val openWakeElapsed: List<Long> = emptyList()
)

internal data class FcmHighPriorityCounters(
    val high: Long = 0,
    val withNotification: Long = 0,
    val withoutNotification: Long = 0,
    val normal: Long = 0,
)

internal class SharedPreferencesFcmHighPriorityStatsStore(
    private val prefs: SharedPreferences,
) : FcmHighPriorityStatsStore {

    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    override fun read(): FcmHighPrioritySnapshot {
        val count = prefs.getInt(KEY_OPEN_COUNT, 0).coerceIn(0, FcmHighPriorityStats.MAX_OPEN)
        val open = ArrayList<Long>(count)
        for (index in 0 until count) {
            val key = openKey(index)
            if (prefs.contains(key)) open.add(prefs.getLong(key, 0L))
        }
        return FcmHighPrioritySnapshot(
            counters = FcmHighPriorityCounters(
                high = prefs.getLong(KEY_HIGH, 0L),
                withNotification = prefs.getLong(KEY_WITH, 0L),
                withoutNotification = prefs.getLong(KEY_WITHOUT, 0L),
                normal = prefs.getLong(KEY_NORMAL, 0L),
            ),
            bootCount = prefs.getInt(KEY_BOOT, 0),
            openWakeElapsed = open
        )
    }

    override fun write(snapshot: FcmHighPrioritySnapshot) {
        val open = snapshot.openWakeElapsed.take(FcmHighPriorityStats.MAX_OPEN)
        val previous = prefs.getInt(KEY_OPEN_COUNT, 0)
        val editor = prefs.edit()
            .putLong(KEY_HIGH, snapshot.counters.high)
            .putLong(KEY_WITH, snapshot.counters.withNotification)
            .putLong(KEY_WITHOUT, snapshot.counters.withoutNotification)
            .putLong(KEY_NORMAL, snapshot.counters.normal)
            .putInt(KEY_BOOT, snapshot.bootCount)
            .putInt(KEY_OPEN_COUNT, open.size)
        open.forEachIndexed { index, at -> editor.putLong(openKey(index), at) }
        val clearUntil = maxOf(previous, open.size)
        for (index in open.size until clearUntil) {
            editor.remove(openKey(index))
        }
        editor.commit()
    }

    private fun openKey(index: Int) = "open_$index"

    private companion object {
        const val PREFS_NAME = "nova_fcm_high_priority_stats"
        const val KEY_HIGH = "high"
        const val KEY_WITH = "with"
        const val KEY_WITHOUT = "without"
        const val KEY_NORMAL = "normal"
        const val KEY_BOOT = "boot"
        const val KEY_OPEN_COUNT = "open_count"
    }
}

/**
 * Sichtbar heißt: Benachrichtigungen sind an und nicht pausiert, der Kanal existiert
 * und ist nicht [NotificationManager.IMPORTANCE_NONE], und seine Kanalgruppe ist nicht
 * gesperrt. Ein fehlender Kanal (importance null, auch vor API 26) zählt als unsichtbar.
 * Pausiert ist [NotificationManager.areNotificationsPaused] ab API 29.
 * Eine gesperrte Gruppe ist [NotificationChannelGroup.isBlocked] ab API 28.
 */
internal fun countsAsVisibleNotification(
    notificationsEnabled: Boolean,
    channelImportance: Int?,
    channelGroupBlocked: Boolean = false,
    notificationsPaused: Boolean = false,
): Boolean {
    val importance = channelImportance
    return notificationsEnabled &&
        !notificationsPaused &&
        !channelGroupBlocked &&
        importance != null &&
        importance != NotificationManager.IMPORTANCE_NONE
}

internal data class FcmChannelVisibility(
    val notificationsEnabled: Boolean,
    val channelImportance: Int?,
    val channelGroupBlocked: Boolean = false,
    val notificationsPaused: Boolean = false,
)

internal fun readPlatformNotificationVisibility(context: Context, channelId: String): FcmChannelVisibility {
    val appContext = context.applicationContext
    val enabled = NotificationManagerCompat.from(appContext).areNotificationsEnabled()
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
        return FcmChannelVisibility(notificationsEnabled = enabled, channelImportance = null)
    }
    val manager = appContext.getSystemService(NotificationManager::class.java)
    val channel = manager?.getNotificationChannel(channelId)
    return FcmChannelVisibility(
        notificationsEnabled = enabled,
        channelImportance = channel?.importance,
        channelGroupBlocked = readChannelGroupBlocked(manager, channel),
        notificationsPaused = readNotificationsPaused(manager),
    )
}

private fun readChannelGroupBlocked(manager: NotificationManager?, channel: NotificationChannel?): Boolean {
    if (manager == null || channel == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
    val groupId = channel.group?.takeIf { it.isNotEmpty() }
    return groupId != null && manager.getNotificationChannelGroup(groupId)?.isBlocked == true
}

private fun readNotificationsPaused(manager: NotificationManager?): Boolean {
    if (manager == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
    return manager.areNotificationsPaused()
}

/**
 * Stellt die Prüfung und das Zählen nur in die Warteschlange.
 * Binder-Aufrufe und commit() laufen auf [FcmHighPriorityStatsAccess.executor].
 * Ein Fehler ändert die Benachrichtigung nicht, und der Aufrufer wartet nicht.
 */
internal fun recordFcmVisibleNotification(context: Context, channelId: String) {
    FcmHighPriorityStatsAccess.post {
        runCatching {
            val visibility = FcmHighPriorityStatsAccess.visibilityReader(context, channelId)
            val visible = countsAsVisibleNotification(
                notificationsEnabled = visibility.notificationsEnabled,
                channelImportance = visibility.channelImportance,
                channelGroupBlocked = visibility.channelGroupBlocked,
                notificationsPaused = visibility.notificationsPaused,
            )
            if (!visible) return@runCatching
            FcmHighPriorityStatsAccess.recordVisible(context)
        }.onFailure { error ->
            appLogger.w(
                "visible notification was not counted (${error.javaClass.simpleName})",
                tag = FcmHighPriorityStats.LOG_TAG
            )
        }
    }
}

/**
 * Eine Instanz pro Prozess. [recordVisible] legt sie mit dem applicationContext an,
 * auch wenn dieser Prozess das Wecksignal nicht selbst empfangen hat.
 * Offene Zeitpunkte kommen dann aus den Preferences.
 *
 * [onWake] und [recordFcmVisibleNotification] stellen nur Arbeit auf [executor].
 * Der Aufrufer blockiert nicht. commit() und die Binder-Abfragen
 * (Benachrichtigungen, Kanal, [Settings.Global.BOOT_COUNT]) laufen auf diesem Thread.
 */
internal object FcmHighPriorityStatsAccess {
    internal val clock: FcmMonotonicClock = ElapsedRealtimeClock

    private val statsThread: Executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "nova-fcm-stats").apply { isDaemon = true }
    }

    @Volatile
    internal var executor: Executor = statsThread

    @Volatile
    internal var visibilityReader: (Context, String) -> FcmChannelVisibility =
        ::readPlatformNotificationVisibility

    private val lock = Any()

    @Volatile
    private var stats: FcmHighPriorityStats? = null

    internal fun post(block: () -> Unit) {
        executor.execute { block() }
    }

    fun onWake(context: Context, priority: FcmOriginalPriority) {
        post {
            runCatching { instance(context).onWakeSignal(priority) }
                .onFailure { error ->
                    appLogger.w(
                        "wake stats failed (${error.javaClass.simpleName})",
                        tag = FcmHighPriorityStats.LOG_TAG
                    )
                }
        }
    }

    fun onVisibleNotification(context: Context) {
        post {
            runCatching { recordVisible(context) }
                .onFailure { error ->
                    appLogger.w(
                        "visible notification was not counted (${error.javaClass.simpleName})",
                        tag = FcmHighPriorityStats.LOG_TAG
                    )
                }
        }
    }

    /** Läuft auf dem Aufrufer. [post] und die Hooks rufen das auf dem Stats-Thread auf. */
    internal fun recordVisible(context: Context) {
        instance(context).onVisibleNotification()
    }

    private fun instance(context: Context): FcmHighPriorityStats {
        stats?.let { return it }
        return synchronized(lock) {
            val appContext = context.applicationContext
            stats ?: FcmHighPriorityStats(
                clock = clock,
                store = SharedPreferencesFcmHighPriorityStatsStore(appContext),
                bootCount = SettingsGlobalBootCount(appContext),
            ).also { stats = it }
        }
    }

    internal fun replaceForTest(installed: FcmHighPriorityStats?, worker: Executor) {
        synchronized(lock) {
            stats = installed
            executor = worker
        }
    }

    internal fun resetForTest() {
        synchronized(lock) {
            stats = null
            executor = statsThread
        }
        visibilityReader = ::readPlatformNotificationVisibility
    }
}
