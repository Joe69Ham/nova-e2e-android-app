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
import com.wire.android.appLogger
import com.wire.android.di.ApplicationContext
import com.wire.android.di.KaliumCoreLogic
import com.wire.android.util.isWebsocketEnabledByDefault
import com.wire.kalium.logic.CoreLogic
import com.wire.kalium.logic.data.auth.PersistentWebSocketStatus
import com.wire.kalium.logic.data.user.UserId
import com.wire.kalium.logic.feature.user.webSocketStatus.AlignPersistentWebSocketWithBuildDefaultResult
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException

/**
 * Nova E2E (29.11.2026): when this build keeps the persistent connection always on (websocket on by default, or no Google
 * services), Network Settings only shows a fixed "ON" and offers no switch. Accounts that stored "off" earlier (signed in with
 * an older build) would then show "ON" but never get the connection, and without push they would receive nothing in the
 * background. This turns the stored value on, so the screen and the real behaviour match. It never turns anything off.
 * Called with every change of the valid accounts or of the stored values (GlobalObserversManager).
 */
@SingleIn(AppScope::class)
class AlignPersistentWebSocketWithDefaultUseCase(
    @KaliumCoreLogic private val coreLogic: CoreLogic,
    private val isAlwaysOn: () -> Boolean,
) {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        @KaliumCoreLogic coreLogic: CoreLogic,
    ) : this(coreLogic, { isWebsocketEnabledByDefault(context) })

    suspend operator fun invoke(validUserIds: List<UserId>, statuses: List<PersistentWebSocketStatus>) {
        if (validUserIds.isEmpty()) return
        val anyValidAccountOff = statuses.any { it.userId in validUserIds && !it.isPersistentWebSocketEnabled }
        if (!anyValidAccountOff || !isAlwaysOn()) return
        try {
            // Only ever turns on. Not the MDM path: the accounts are not marked as set by MDM, and the native push
            // fallback leaves the websocket alone in this build (kalium AlignPersistentWebSocketWithBuildDefaultUseCase).
            when (val result = coreLogic.getGlobalScope().alignPersistentWebSocketWithBuildDefault()) {
                is AlignPersistentWebSocketWithBuildDefaultResult.Failure ->
                    appLogger.e("Nova: could not turn on the stored persistent connection value: ${result.failure}")
                // Success, or nothing to do (e.g. not forced by the build default, accounts set by MDM are skipped)
                else -> appLogger.i("Nova: persistent connection aligned with the build default: $result")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            appLogger.e("Nova: could not turn on the stored persistent connection value", e)
        }
    }
}
