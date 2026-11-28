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

package com.wire.android.services

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.wire.android.BuildConfig
import com.wire.android.appLogger
import com.wire.android.di.KaliumCoreLogic
import com.wire.android.di.metro.wireApplicationGraph
import com.wire.android.util.NetworkUtil
import com.wire.android.util.dispatchers.DispatcherProvider
import com.wire.android.workmanager.worker.enqueuePlannedNotificationFetch
import com.wire.android.workmanager.worker.enqueueWakeFanout
import com.wire.android.ui.nova.NovaDeviceSupport
import com.wire.kalium.logic.CoreLogic
import com.wire.kalium.logic.feature.notificationToken.Result
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale
import dev.zacsweers.metro.Inject

class WireFirebaseMessagingService : FirebaseMessagingService() {

    @Inject
    @KaliumCoreLogic
    lateinit var coreLogic: CoreLogic

    @Inject
    lateinit var networkUtil: NetworkUtil

    @Inject
    lateinit var dispatcherProvider: DispatcherProvider

    private val scope by lazy {
        // There's no UI, no need to run anything using the Main/UI Dispatcher
        CoroutineScope(SupervisorJob() + dispatcherProvider.default())
    }

    private val notificationFetchPlanner = FcmNotificationFetchPlanner()

    override fun onCreate() {
        if (NovaDeviceSupport.isBlocked) { // Nova E2E: 32-Bit-Gerät – Kalium nicht anfassen
            super.onCreate()
            return
        }
        val graph = wireApplicationGraph
        coreLogic = graph.coreLogic
        networkUtil = graph.networkUtil
        dispatcherProvider = graph.dispatcherProvider
        super.onCreate()
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        if (NovaDeviceSupport.isBlocked) return // Nova E2E: 32-Bit-Gerät – kein Abruf, kein core-crypto
        appLogger.i(
            String.format(
                Locale.US,
                "$TAG: onMessageReceived(), ID: %s, Delay: %d, Priority: %d, Original Priority: %d, Network: %s",
                message.messageId,
                System.currentTimeMillis() - message.sentTime,
                message.priority,
                message.originalPriority,
                networkUtil.getNetworkStatus()
            )
        )
        // Nova E2E: inhaltsloses Wecksignal (v=1, kein user) reiht nur den Fan-out-Worker ein.
        // Der liest die Sitzungen und reiht je gültiger Sitzung denselben Abruf ein.
        // enqueueUniqueWork speichert asynchron und kehrt sofort zurück.
        // Es wartet weder auf das Speichern noch auf den Lauf.
        // Das alte Format (data["user"] gesetzt) bleibt der bisherige einzelne Job.
        if (notificationFetchPlanner.isContentlessWakeSignal(message.data)) {
            val fanout = notificationFetchPlanner.planWakeFanout()
            appLogger.i("$TAG: contentless wake signal, scheduling fan-out")
            enqueueWakeFanout(applicationContext, fanout)
        } else {
            enqueueNotificationFetchWorker(notificationFetchPlanner.planLegacyUser(message.data))
        }

        // Nova E2E: originalPriority (nicht die von FCM abgesenkte priority). Nur lokale Zähler, nichts nach außen.
        // Nach dem Einreihen: ein Fehler in der Statistik darf das Wecksignal nicht mehr verhindern.
        runCatching {
            FcmHighPriorityStatsAccess.onWake(applicationContext, fcmOriginalPriority(message.originalPriority))
        }.onFailure { error ->
            appLogger.w("$TAG: wake stats failed (${error.javaClass.simpleName})")
        }

        appLogger.i("$TAG: onMessageReceived End")
    }

    private fun fcmOriginalPriority(priority: Int): FcmOriginalPriority = when (priority) {
        RemoteMessage.PRIORITY_HIGH -> FcmOriginalPriority.HIGH
        RemoteMessage.PRIORITY_NORMAL -> FcmOriginalPriority.NORMAL
        else -> FcmOriginalPriority.OTHER
    }

    private fun enqueueNotificationFetchWorker(plan: PlannedNotificationFetch) {
        enqueuePlannedNotificationFetch(applicationContext, plan)
    }

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        if (NovaDeviceSupport.isBlocked) return // Nova E2E: 32-Bit-Gerät – Token nicht bei Kalium speichern
        scope.launch {
            coreLogic.globalScope {
                saveNotificationToken(token, "GCM", BuildConfig.FIREBASE_PUSH_SENDER_ID)
            }.let { result ->
                when (result) {
                    is Result.Failure.Generic ->
                        appLogger.e("$TAG: token registration has an issue : ${result.failure} ")
                    Result.Success ->
                        appLogger.i("$TAG: token registered successfully")
                }
            }
        }
    }

    override fun onDestroy() {
        if (NovaDeviceSupport.isBlocked) { // Nova E2E: nichts injiziert, kein Scope angelegt
            super.onDestroy()
            return
        }
        scope.cancel()
        appLogger.i("$TAG: onDestroy")
        super.onDestroy()
    }

    companion object {
        private const val TAG = "WireFirebaseMessagingService"
    }
}
