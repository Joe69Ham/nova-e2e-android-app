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
import android.net.Uri
import android.os.Bundle
import android.telecom.Connection
import android.telecom.ConnectionRequest
import android.telecom.ConnectionService
import android.telecom.DisconnectCause
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import com.wire.android.appLogger
import java.util.concurrent.ConcurrentHashMap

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
    private const val EXTRA_CALL_KEY = "nova_call_key"

    /** Was zu einem klingelnden Anruf gehört: Anzeige der Klingel-UI und die Aktionen der Benachrichtigung. */
    class IncomingCall(
        val displayName: String,
        val showIncomingCallUi: () -> Unit,
        val answer: PendingIntent,
        val decline: PendingIntent,
        val hangUp: PendingIntent,
    )

    private val pending = ConcurrentHashMap<String, IncomingCall>()
    private val connections = ConcurrentHashMap<String, NovaConnection>()

    fun key(userId: String, conversationId: String) = "$userId|$conversationId"

    private fun handle(context: Context) =
        PhoneAccountHandle(ComponentName(context, NovaCallConnectionService::class.java), ACCOUNT_ID)

    private fun telecom(context: Context) = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager

    /** Einmal beim App-Start: Nova E2E als selbstverwaltetes Anrufkonto anmelden. */
    fun register(context: Context) {
        runCatching {
            val account = PhoneAccount.builder(handle(context), "Nova E2E")
                .setCapabilities(PhoneAccount.CAPABILITY_SELF_MANAGED)
                .build()
            telecom(context)?.registerPhoneAccount(account)
        }.onFailure { appLogger.w("$TAG: registerPhoneAccount failed: ${it.message}") }
    }

    /**
     * Meldet einen eingehenden Anruf. Bei Erfolg zeigt das System über [Connection.onShowIncomingCallUi] die
     * Klingel-UI an; sonst wird [IncomingCall.showIncomingCallUi] sofort aufgerufen.
     */
    fun reportIncomingCall(context: Context, key: String, call: IncomingCall) {
        if (connections.containsKey(key) || pending.containsKey(key)) {
            call.showIncomingCallUi()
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
        pending[key] = call
        val extras = Bundle().apply {
            putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle)
            putBundle(TelecomManager.EXTRA_INCOMING_CALL_EXTRAS, Bundle().apply { putString(EXTRA_CALL_KEY, key) })
        }
        runCatching { telecom.addNewIncomingCall(handle, extras) }.onFailure {
            appLogger.w("$TAG: addNewIncomingCall failed: ${it.message}")
            pending.remove(key)
            call.showIncomingCallUi()
        }
    }

    /** Der Anruf klingelt nicht mehr (angenommen, abgelehnt, anderswo angenommen oder vom Anrufer beendet). */
    fun endRinging(key: String) {
        pending.remove(key)
        connections[key]?.takeIf { it.state == Connection.STATE_RINGING }?.let {
            it.setDisconnected(DisconnectCause(DisconnectCause.OTHER))
            it.destroy()
            connections.remove(key)
        }
    }

    /** Der Anruf ist beendet. */
    fun endCall(key: String) {
        pending.remove(key)
        connections.remove(key)?.let {
            it.setDisconnected(DisconnectCause(DisconnectCause.LOCAL))
            it.destroy()
        }
    }

    internal fun createConnection(request: ConnectionRequest?): Connection? {
        val key = request?.extras?.getString(EXTRA_CALL_KEY)
            ?: request?.extras?.getBundle(TelecomManager.EXTRA_INCOMING_CALL_EXTRAS)?.getString(EXTRA_CALL_KEY)
            ?: return null
        val call = pending.remove(key) ?: return null
        return NovaConnection(key, call).also { connections[key] = it }
    }

    internal fun failed(request: ConnectionRequest?) {
        val key = request?.extras?.getString(EXTRA_CALL_KEY)
            ?: request?.extras?.getBundle(TelecomManager.EXTRA_INCOMING_CALL_EXTRAS)?.getString(EXTRA_CALL_KEY)
            ?: return
        pending.remove(key)?.showIncomingCallUi()
    }

    internal fun forget(key: String) {
        connections.remove(key)
    }

    private fun PendingIntent.fire() = runCatching { send() }.onFailure { appLogger.w("$TAG: action failed: ${it.message}") }

    internal class NovaConnection(private val key: String, private val call: IncomingCall) : Connection() {
        init {
            connectionProperties = PROPERTY_SELF_MANAGED
            audioModeIsVoip = true
            setAddress(Uri.fromParts("nova-e2e", key, null), TelecomManager.PRESENTATION_ALLOWED)
            setCallerDisplayName(call.displayName, TelecomManager.PRESENTATION_ALLOWED)
            setInitializing()
            setRinging()
        }

        override fun onShowIncomingCallUi() = call.showIncomingCallUi()

        override fun onAnswer() {
            setActive()
            call.answer.fire()
        }

        override fun onAnswer(videoState: Int) = onAnswer()

        override fun onReject() {
            call.decline.fire()
            close(DisconnectCause.REJECTED)
        }

        override fun onDisconnect() {
            call.hangUp.fire()
            close(DisconnectCause.LOCAL)
        }

        override fun onAbort() = close(DisconnectCause.OTHER)

        private fun close(cause: Int) {
            setDisconnected(DisconnectCause(cause))
            destroy()
            forget(key)
        }
    }
}

class NovaCallConnectionService : ConnectionService() {
    override fun onCreateIncomingConnection(account: PhoneAccountHandle?, request: ConnectionRequest?): Connection =
        NovaTelecom.createConnection(request) ?: Connection.createFailedConnection(DisconnectCause(DisconnectCause.ERROR))

    override fun onCreateIncomingConnectionFailed(account: PhoneAccountHandle?, request: ConnectionRequest?) =
        NovaTelecom.failed(request)
}
