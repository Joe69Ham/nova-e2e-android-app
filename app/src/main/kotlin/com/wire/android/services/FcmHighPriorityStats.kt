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

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import com.wire.android.appLogger

/**
 * Zählt auf dem Gerät, wie viele FCM-Wecksignale mit Original-Priorität HIGH
 * innerhalb von [WINDOW_MS] keine sichtbare Benachrichtigung bekommen.
 *
 * Eine sichtbare Benachrichtigung schließt jedes HIGH-Wecksignal, dessen
 * Fenster noch offen ist, und jedes Signal höchstens einmal. Weitere
 * Benachrichtigungen ändern die Zähler dann nicht. Ohne Benachrichtigung
 * bis zum Fensterende zählt es als "ohne".
 *
 * Das Fenster misst [SystemClock.elapsedRealtime], nicht die Wanduhr.
 * Eine Änderung der Uhrzeit verschiebt es nicht.
 *
 * Dauerhaft liegen nur vier Zahlen in den SharedPreferences: HIGH gesamt,
 * mit Benachrichtigung, ohne, NORMAL gesamt. Zeitpunkte offener Signale
 * bleiben nur im Speicher und fallen mit dem Fenster weg. Stirbt der Prozess
 * vorher, zählt das offene Signal beim nächsten Start als ohne. Nichts
 * verlässt das Gerät.
 */
internal class FcmHighPriorityStats(
    private val clock: FcmMonotonicClock,
    private val store: FcmHighPriorityStatsStore,
    private val windowMs: Long = WINDOW_MS,
    private val logEvery: Long = LOG_EVERY,
    private val log: (String) -> Unit = { line -> appLogger.i(line, tag = LOG_TAG) },
) {
    private val pendingWakeAt = ArrayDeque<Long>()
    private var counters: FcmHighPriorityCounters

    init {
        val stored = store.read()
        val unfinished = stored.high - stored.withNotification - stored.withoutNotification
        counters = if (unfinished > 0L) {
            stored.copy(withoutNotification = stored.withoutNotification + unfinished).also(store::write)
        } else {
            stored
        }
    }

    fun onWakeSignal(priority: FcmOriginalPriority) {
        synchronized(this) {
            val expired = dropExpired()
            when (priority) {
                FcmOriginalPriority.HIGH -> {
                    counters = counters.copy(
                        high = counters.high + 1,
                        withoutNotification = counters.withoutNotification + expired,
                    )
                    pendingWakeAt.addLast(clock.now())
                    store.write(counters)
                    if (counters.high % logEvery == 0L) log(logLine())
                }
                FcmOriginalPriority.NORMAL -> {
                    counters = counters.copy(
                        normal = counters.normal + 1,
                        withoutNotification = counters.withoutNotification + expired,
                    )
                    store.write(counters)
                }
                FcmOriginalPriority.OTHER -> persistExpired(expired)
            }
        }
    }

    fun onVisibleNotification() {
        synchronized(this) {
            val expired = dropExpired()
            val matched = pendingWakeAt.size.toLong()
            if (matched == 0L) {
                persistExpired(expired)
                return
            }
            pendingWakeAt.clear()
            counters = counters.copy(
                withNotification = counters.withNotification + matched,
                withoutNotification = counters.withoutNotification + expired,
            )
            store.write(counters)
        }
    }

    fun snapshot(): FcmHighPriorityCounters {
        synchronized(this) {
            persistExpired(dropExpired())
            return counters
        }
    }

    private fun persistExpired(expired: Long) {
        if (expired == 0L) return
        counters = counters.copy(withoutNotification = counters.withoutNotification + expired)
        store.write(counters)
    }

    /** Entfernt abgelaufene Wecksignale. Der Zähler steigt erst in [persistExpired]. */
    private fun dropExpired(): Long {
        val now = clock.now()
        var expired = 0L
        while (pendingWakeAt.isNotEmpty() && now - pendingWakeAt.first() > windowMs) {
            pendingWakeAt.removeFirst()
            expired++
        }
        return expired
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

internal enum class FcmOriginalPriority {
    HIGH,
    NORMAL,
    OTHER,
}

/** Nur die vier Zähler. Keine Kennungen, Namen, Inhalte oder Zeitstempel. */
internal interface FcmHighPriorityStatsStore {
    fun read(): FcmHighPriorityCounters
    fun write(counters: FcmHighPriorityCounters)
}

internal data class FcmHighPriorityCounters(
    val high: Long = 0,
    val withNotification: Long = 0,
    val withoutNotification: Long = 0,
    val normal: Long = 0,
)

internal class SharedPreferencesFcmHighPriorityStatsStore(
    context: Context,
) : FcmHighPriorityStatsStore {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun read(): FcmHighPriorityCounters = FcmHighPriorityCounters(
        high = prefs.getLong(KEY_HIGH, 0L),
        withNotification = prefs.getLong(KEY_WITH, 0L),
        withoutNotification = prefs.getLong(KEY_WITHOUT, 0L),
        normal = prefs.getLong(KEY_NORMAL, 0L),
    )

    override fun write(counters: FcmHighPriorityCounters) {
        prefs.edit()
            .putLong(KEY_HIGH, counters.high)
            .putLong(KEY_WITH, counters.withNotification)
            .putLong(KEY_WITHOUT, counters.withoutNotification)
            .putLong(KEY_NORMAL, counters.normal)
            .apply()
    }

    private companion object {
        const val PREFS_NAME = "nova_fcm_high_priority_stats"
        const val KEY_HIGH = "high"
        const val KEY_WITH = "with"
        const val KEY_WITHOUT = "without"
        const val KEY_NORMAL = "normal"
    }
}

/**
 * Eine Instanz pro Prozess. Die Benachrichtigungs-Manager rufen [onVisibleNotification]
 * auch dann auf, wenn in diesem Prozess noch kein Wecksignal ankam: dann ist nichts offen.
 */
internal object FcmHighPriorityStatsAccess {
    internal val clock: FcmMonotonicClock = ElapsedRealtimeClock

    private val lock = Any()

    @Volatile
    private var stats: FcmHighPriorityStats? = null

    fun onWake(context: Context, priority: FcmOriginalPriority) {
        instance(context).onWakeSignal(priority)
    }

    fun onVisibleNotification() {
        stats?.onVisibleNotification()
    }

    private fun instance(context: Context): FcmHighPriorityStats {
        stats?.let { return it }
        return synchronized(lock) {
            stats ?: FcmHighPriorityStats(
                clock = clock,
                store = SharedPreferencesFcmHighPriorityStatsStore(context.applicationContext),
            ).also { stats = it }
        }
    }
}
