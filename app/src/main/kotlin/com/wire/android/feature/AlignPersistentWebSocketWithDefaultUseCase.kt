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

package com.wire.android.feature

import android.content.Context
import androidx.work.WorkManager
import com.wire.android.appLogger
import com.wire.android.di.ApplicationContext
import com.wire.android.di.KaliumCoreLogic
import com.wire.android.util.isWebsocketEnabledByDefault
import com.wire.android.workmanager.worker.enqueuePeriodicPersistentWebsocketCheckWorker
import com.wire.kalium.logic.CoreLogic
import com.wire.kalium.logic.data.auth.PersistentWebSocketStatus
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.user.webSocketStatus.SetAllPersistentWebSocketEnabledResult
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Nova E2E (29.11.2026): when this build keeps the persistent connection always on (websocket on by default, or no Google
 * services), Network Settings only shows a fixed "ON" and offers no switch. Accounts that stored "off" earlier (signed in with
 * an older build) would then show "ON" but never get the connection, and without push they would receive nothing in the
 * background. This turns the stored value on, so the screen and the real behaviour match. It never turns anything off.
 * Called with every change of the valid accounts or of the stored values (GlobalObserversManager). A failed attempt (storage
 * failure, account busy, exception) is retried after [retryDelays] while nothing changes; a change cancels the retries and
 * starts a new alignment with the new values (collectLatest). After the last retry it waits for the next change or app start.
 * The PersistentWebSocketService is not started from here (a background start is restricted on Android 12+): WireActivityViewModel
 * starts it as soon as an account is on, and after a successful alignment the PersistentWebsocketCheckWorker is scheduled, which
 * starts it also when no activity runs.
 */
@SingleIn(AppScope::class)
class AlignPersistentWebSocketWithDefaultUseCase(
    @KaliumCoreLogic private val coreLogic: CoreLogic,
    val retryDelays: List<Duration> = DEFAULT_RETRY_DELAYS,
    private val onAligned: () -> Unit = {},
    private val isAlwaysOn: () -> Boolean,
) {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        @KaliumCoreLogic coreLogic: CoreLogic,
    ) : this(
        coreLogic = coreLogic,
        // Same as WireActivityViewModel when an account is on: the worker starts the service also if no activity runs
        // (e.g. the process was woken in the background), where a start from here would be restricted.
        onAligned = { WorkManager.getInstance(context).enqueuePeriodicPersistentWebsocketCheckWorker() },
        isAlwaysOn = { isWebsocketEnabledByDefault(context) },
    )

    suspend operator fun invoke(validUserIds: List<UserId>, statuses: List<PersistentWebSocketStatus>) {
        if (validUserIds.isEmpty()) return
        val anyValidAccountOff = statuses.any { it.userId in validUserIds && !it.isPersistentWebSocketEnabled }
        if (!anyValidAccountOff || !isAlwaysOn()) return
        if (tryAlign()) return
        for (wait in retryDelays) {
            delay(wait)
            if (tryAlign()) return
        }
        appLogger.e("Nova: gave up turning on the stored persistent connection value until the next change or app start")
    }

    /** @return `true` if the stored values were turned on */
    private suspend fun tryAlign(): Boolean = try {
        // only ever writes true; same global writer as the MDM path in WireActivityViewModel
        when (val result = coreLogic.getGlobalScope().setAllPersistentWebSocketEnabled(true)) {
            is SetAllPersistentWebSocketEnabledResult.Success -> {
                appLogger.i("Nova: persistent connection is always on in this build, stored value turned on")
                try {
                    onAligned()
                } catch (e: Exception) {
                    appLogger.e("Nova: could not schedule the persistent connection check", e)
                }
                true
            }
            is SetAllPersistentWebSocketEnabledResult.Failure -> {
                appLogger.e("Nova: could not turn on the stored persistent connection value: ${result.failure}")
                false
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        appLogger.e("Nova: could not turn on the stored persistent connection value", e)
        false
    }

    companion object {
        val DEFAULT_RETRY_DELAYS: List<Duration> = listOf(5.seconds, 30.seconds, 2.minutes)
    }
}
