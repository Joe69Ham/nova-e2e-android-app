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

package com.wire.android.calling.telecom

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.telecom.Connection
import android.telecom.ConnectionRequest
import android.telecom.ConnectionService
import android.telecom.DisconnectCause
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import com.wire.android.appLogger

/**
 * Meldet eingehende Anrufe über Androids Telecom-Framework (selbstverwalteter ConnectionService).
 *
 * Das System weiß dadurch, dass ein Anruf klingelt bzw. läuft: Bluetooth-/Auto-Tasten zum Annehmen und Auflegen,
 * Vorrang vor anderen Audio-Apps, „Nicht stören“-Ausnahmen für Anrufe. Die Klingel-Oberfläche bleibt die
 * vorhandene Anruf-Benachrichtigung mit Vollbild-Intent; sie wird angezeigt, sobald das System
 * [Connection.onShowIncomingCallUi] aufruft. Lehnt das System den Anruf ab (z. B. weil gerade ein Mobilfunkanruf
 * läuft), wird die Benachrichtigung direkt gezeigt, so wie vorher.
 */
object NovaTelecom {

    private const val TAG = "NovaTelecom"
    private const val ACCOUNT_ID = "nova-e2e"
    private const val ADDRESS_SCHEME = "nova-e2e"
    private const val EXTRA_CALL_KEY = "nova_call_key"
    private const val EXTRA_REQUEST_ID = "nova_request_id"

    /** Was zu einem klingelnden Anruf gehört: Anzeige der Klingel-UI und die Aktionen der Benachrichtigung. */
    class IncomingCall(
        val displayName: String,
        val showIncomingCallUi: () -> Unit,
        val answer: PendingIntent,
        val decline: PendingIntent,
        val hangUp: PendingIntent,
    )

    /** [uiShown]: the watchdog already showed the ringing UI; Telecom may still create the connection later. */
    private data class IncomingRequest(val id: Long, val call: IncomingCall, val uiShown: Boolean = false)

    private var nextRequestId = 0L
    private val pending = mutableMapOf<String, IncomingRequest>()
    private val connections = mutableMapOf<String, NovaConnection>()

    /**
     * Nova E2E (02.12.2026, Wire-Vergleich Nr. 10): Telecom may never call back after [TelecomManager.addNewIncomingCall]
     * (binding problems, OEM Telecom, a call of another app shows Telecom's own UI). Without a fallback the call would
     * not ring at all, so the ringing UI is shown directly after [INCOMING_UI_WATCHDOG_MS].
     */
    internal const val INCOMING_UI_WATCHDOG_MS = 2_500L
    private val watchdogHandler by lazy { Handler(Looper.getMainLooper()) }

    fun key(userId: String, conversationId: String) = "$userId|$conversationId"

    private fun handle(context: Context) =
        PhoneAccountHandle(ComponentName(context, NovaCallConnectionService::class.java), ACCOUNT_ID)

    private fun telecom(context: Context) = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager

    /** Einmal beim App-Start: Nova E2E als selbstverwaltetes Anrufkonto anmelden. */
    fun register(context: Context) {
        runCatching {
            val account = PhoneAccount.builder(handle(context), "Nova E²E")
                .setCapabilities(PhoneAccount.CAPABILITY_SELF_MANAGED)
                .build()
            telecom(context)?.registerPhoneAccount(account)
        }.onFailure { appLogger.w("$TAG: registerPhoneAccount failed: ${it.message}") }
    }

    /**
     * Meldet einen eingehenden Anruf. Bei Erfolg zeigt das System über [Connection.onShowIncomingCallUi] die
     * Klingel-UI an; sonst wird [IncomingCall.showIncomingCallUi] sofort aufgerufen.
     */
    @Synchronized
    fun reportIncomingCall(context: Context, key: String, call: IncomingCall) {
        connections[key]?.let {
            if (it.state == Connection.STATE_RINGING) {
                it.updateIncomingCall(call)
                return
            }
            // A leftover ACTIVE/ANSWERED connection is what Telecom reports as the phantom
            // "ongoing call" on the next incoming. Drop it so this ring is the only live call.
            close(key, it, DisconnectCause.OTHER)
        }
        pending[key]?.let {
            pending[key] = it.copy(call = call)
            if (it.uiShown) call.showIncomingCallUi()
            return
        }

        val telecom = telecom(context)
        val handle = handle(context)
        val permitted = runCatching { telecom?.isIncomingCallPermitted(handle) == true }.getOrDefault(false)
        if (telecom == null || !permitted) {
            appLogger.i("$TAG: incoming call not permitted by telecom, showing notification only")
            call.showIncomingCallUi()
            return
        }
        val request = IncomingRequest(++nextRequestId, call)
        pending[key] = request
        val incomingExtras = Bundle().apply {
            putString(EXTRA_CALL_KEY, key)
            putLong(EXTRA_REQUEST_ID, request.id)
        }
        val extras = Bundle().apply {
            putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle)
            putParcelable(TelecomManager.EXTRA_INCOMING_CALL_ADDRESS, addressUri(key))
            putBundle(TelecomManager.EXTRA_INCOMING_CALL_EXTRAS, incomingExtras)
        }
        runCatching { telecom.addNewIncomingCall(handle, extras) }.onSuccess {
            watchdogHandler.postDelayed({ onIncomingUiWatchdog(key, request.id) }, INCOMING_UI_WATCHDOG_MS)
        }.onFailure {
            appLogger.w("$TAG: addNewIncomingCall failed: ${it.message}")
            if (pending[key]?.id == request.id) pending.remove(key)?.call?.showIncomingCallUi()
        }
    }

    /** Shows the ringing UI if Telecom neither created the connection nor showed its UI for this request in time. */
    @Synchronized
    internal fun onIncomingUiWatchdog(key: String, requestId: Long) {
        pending[key]?.takeIf { it.id == requestId && !it.uiShown }?.let {
            appLogger.w("$TAG: no Telecom callback after ${INCOMING_UI_WATCHDOG_MS}ms, showing the ringing UI directly")
            // Grok 02.12.: the request stays pending, a late onCreateIncomingConnection still gets its connection
            // (Bluetooth, car, audio focus); only the UI is not shown a second time.
            pending[key] = it.copy(uiShown = true)
            it.call.showIncomingCallUi()
            return
        }
        connections[key]?.takeIf { it.requestId == requestId }?.let { connection ->
            whileRinging(connection) { connection.showIncomingCallUiFromWatchdog() }
        }
    }

    /** Called by the app after the local user has confirmed the answer and has audio permission. */
    @Synchronized
    internal fun activate(key: String): NovaConnection? {
        pending.remove(key)
        val connection = connections[key] ?: return null
        if (connection.state == Connection.STATE_RINGING || connection.state == Connection.STATE_INITIALIZING) {
            connection.setActive()
        }
        return connection.takeIf { it.state == Connection.STATE_ACTIVE }
    }

    @Synchronized
    fun endRinging(key: String) {
        pending.remove(key)
        connections[key]?.takeIf {
            it.state == Connection.STATE_RINGING || it.state == Connection.STATE_INITIALIZING
        }?.let {
            close(key, it, DisconnectCause.OTHER)
        }
    }

    /** Disconnects any live connection for this conversation, including ACTIVE after hang-up. */
    @Synchronized
    fun endCall(key: String) {
        pending.remove(key)
        connections[key]?.let { close(key, it, DisconnectCause.LOCAL) }
    }

    internal fun endCall(connection: NovaConnection) = close(connection.key, connection, DisconnectCause.OTHER)

    internal fun addressUri(key: String): Uri = Uri.fromParts(ADDRESS_SCHEME, key, null)

    @Synchronized
    internal fun createConnection(request: ConnectionRequest?): Connection? {
        val extras = request?.callExtras() ?: return null
        val key = extras.getString(EXTRA_CALL_KEY) ?: return null
        val incoming = pending[key]?.takeIf { it.id == extras.getLong(EXTRA_REQUEST_ID) } ?: return null
        pending.remove(key)
        return NovaConnection(key, incoming.call, incoming.id, uiAlreadyShown = incoming.uiShown).also { connections[key] = it }
    }

    @Synchronized
    internal fun failed(request: ConnectionRequest?) {
        val extras = request?.callExtras() ?: return
        val key = extras.getString(EXTRA_CALL_KEY) ?: return
        if (pending[key]?.id == extras.getLong(EXTRA_REQUEST_ID)) {
            pending.remove(key)?.takeIf { !it.uiShown }?.call?.showIncomingCallUi()
        }
    }

    private fun ConnectionRequest.callExtras(): Bundle? =
        extras?.takeIf { it.containsKey(EXTRA_CALL_KEY) }
            ?: extras?.getBundle(TelecomManager.EXTRA_INCOMING_CALL_EXTRAS)

    @Synchronized
    private fun close(key: String, connection: NovaConnection, cause: Int, action: PendingIntent? = null) {
        if (connections[key] !== connection) return
        connections.remove(key)
        connection.setDisconnected(DisconnectCause(cause))
        connection.destroy()
        action?.fire()
        connection.releaseCallPayload()
    }

    /**
     * Telecom can mark a connection disconnected from [ConnectionService.onUnbind] without
     * going through [close]. Drop those entries and their notification actions. Ringing and
     * active connections stay as they are: an in-flight call must still answer, reject, and hang up.
     */
    @Synchronized
    internal fun releaseUnboundConnections() {
        val staleKeys = connections.filterValues { it.state == Connection.STATE_DISCONNECTED }.keys.toList()
        staleKeys.forEach { key ->
            val connection = connections.remove(key) ?: return@forEach
            connection.releaseCallPayload()
            runCatching { connection.destroy() }
        }
    }

    @Synchronized
    private fun disconnect(connection: NovaConnection) =
        close(connection.key, connection, DisconnectCause.LOCAL, connection.disconnectAction())

    @Synchronized
    private fun whileRinging(connection: NovaConnection, action: () -> Unit) {
        if (connections[connection.key] === connection && connection.state == Connection.STATE_RINGING) action()
    }

    private fun PendingIntent.fire() = runCatching { send() }.onFailure { appLogger.w("$TAG: action failed: ${it.message}") }

    internal class NovaConnection(
        internal val key: String,
        incoming: IncomingCall,
        internal val requestId: Long = 0,
        uiAlreadyShown: Boolean = false,
    ) : Connection() {
        private var call: IncomingCall? = incoming
        private var hasShownIncomingCallUi = uiAlreadyShown

        init {
            connectionProperties = PROPERTY_SELF_MANAGED
            audioModeIsVoip = true
            setAddress(addressUri(key), TelecomManager.PRESENTATION_ALLOWED)
            setCallerDisplayName(incoming.displayName, TelecomManager.PRESENTATION_ALLOWED)
            setInitializing()
            setRinging()
        }

        internal fun updateIncomingCall(updatedCall: IncomingCall) {
            call = updatedCall
            setCallerDisplayName(updatedCall.displayName, TelecomManager.PRESENTATION_ALLOWED)
            if (hasShownIncomingCallUi) updatedCall.showIncomingCallUi()
        }

        /** Drops notification actions and the UI lambda once the connection is gone. */
        internal fun releaseCallPayload() {
            call = null
        }

        /** Telecom created the connection but did not ask for the UI (e.g. its own UI for a parallel call). */
        internal fun showIncomingCallUiFromWatchdog() {
            if (hasShownIncomingCallUi) return
            appLogger.w("$TAG: Telecom did not ask for the ringing UI in time, showing it directly")
            hasShownIncomingCallUi = true
            call?.showIncomingCallUi()
        }

        override fun onShowIncomingCallUi() = whileRinging(this) {
            // Grok 02.12.: the watchdog showed it already; posting again would fire the full-screen intent twice.
            if (hasShownIncomingCallUi) return@whileRinging
            hasShownIncomingCallUi = true
            call?.showIncomingCallUi()
        }

        override fun onAnswer() = whileRinging(this) {
            setActive()
            call?.answer?.fire()
        }

        override fun onAnswer(videoState: Int) = onAnswer()

        override fun onReject() = whileRinging(this) {
            call?.decline?.let { close(key, this, DisconnectCause.REJECTED, it) }
        }

        override fun onDisconnect() = disconnect(this)

        internal fun disconnectAction() = call?.let { if (state == STATE_RINGING) it.decline else it.hangUp }

        override fun onAbort() = close(key, this, DisconnectCause.OTHER)
    }
}

class NovaCallConnectionService : ConnectionService() {
    override fun onCreateIncomingConnection(account: PhoneAccountHandle?, request: ConnectionRequest?): Connection =
        NovaTelecom.createConnection(request) ?: Connection.createFailedConnection(DisconnectCause(DisconnectCause.ERROR))

    override fun onCreateIncomingConnectionFailed(account: PhoneAccountHandle?, request: ConnectionRequest?) =
        NovaTelecom.failed(request)

    override fun onUnbind(intent: Intent?): Boolean {
        val unbound = super.onUnbind(intent)
        NovaTelecom.releaseUnboundConnections()
        return unbound
    }

    override fun onDestroy() {
        super.onDestroy()
        NovaTelecom.releaseUnboundConnections()
        // Framework-Binder hält den leeren Dienst bis zur GC im Systemprozess, die App hält ihn nicht.
    }
}
