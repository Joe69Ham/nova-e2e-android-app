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
 * background. kalium's AlignPersistentWebSocketWithBuildDefaultUseCase turns the stored value on (never off, never over MDM
 * or an unwritten user/MDM setting) and, when forced only at runtime, forgets the native push fallback markers so a pending
 * cleanup cannot turn the aligned websocket off again.
 * Called at every app start (first emission in GlobalObserversManager) and with every change of the valid accounts or of the
 * stored values, with the app's current runtime value as `forced`. kalium serializes it with the PushTokenUpdater of each
 * account (PersistentWebSocketStatusLock), so it does not depend on which of them starts first.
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

    suspend operator fun invoke(validUserIds: List<UserId>, @Suppress("UNUSED_PARAMETER") statuses: List<PersistentWebSocketStatus>) {
        if (validUserIds.isEmpty()) return
        try {
            val result = coreLogic.getGlobalScope().alignPersistentWebSocketWithBuildDefault(forced = isAlwaysOn())
            // Success and NotForced (connection optional in this build) need nothing here.
            if (result is AlignPersistentWebSocketWithBuildDefaultResult.Failure) {
                appLogger.e("Nova: could not align the stored persistent connection value: ${result.failure}")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            appLogger.e("Nova: could not align the stored persistent connection value", e)
        }
    }
}
