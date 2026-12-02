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

import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.Bundle
import android.telecom.Connection
import android.telecom.ConnectionRequest
import android.telecom.DisconnectCause
import android.telecom.TelecomManager
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class NovaTelecomTest {
    private val key = NovaTelecom.key("account", "conversation")
    private val telecom = mockk<TelecomManager>()
    private val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Application>()) {
        override fun getSystemService(name: String): Any? =
            if (name == Context.TELECOM_SERVICE) telecom else super.getSystemService(name)
    }
    private var createdConnection: NovaTelecom.NovaConnection? = null
    private val requests = mutableListOf<Bundle>()
    private val showIncomingCallUi = mockk<() -> Unit>(relaxed = true)
    private val answer = mockk<PendingIntent>(relaxUnitFun = true)
    private val decline = mockk<PendingIntent>(relaxUnitFun = true)
    private val hangUp = mockk<PendingIntent>(relaxUnitFun = true)

    init {
        every { telecom.isIncomingCallPermitted(any()) } returns true
        every { telecom.addNewIncomingCall(any(), capture(requests)) } returns Unit
    }

    @After
    fun tearDown() {
        NovaTelecom.endRinging(key)
        createdConnection?.let(NovaTelecom::endCall)
    }

    @Test
    fun `app answer activates and removes the connection after hangup`() {
        val connection = createIncomingConnection()
        assertEquals(Connection.STATE_RINGING, connection.state)

        assertEquals(connection, NovaTelecom.activate(key))
        NovaTelecom.endRinging(key)
        connection.onShowIncomingCallUi()
        assertEquals(Connection.STATE_ACTIVE, connection.state)
        verify(exactly = 0) { showIncomingCallUi() }

        NovaTelecom.endCall(connection)
        assertEquals(Connection.STATE_DISCONNECTED, connection.state)
    }

    @Test
    fun `system answer sets ACTIVE immediately so Telecom does not stay ANSWERED`() {
        val connection = createIncomingConnection()
        connection.onAnswer()
        verify(exactly = 1) { answer.send() }
        assertEquals(Connection.STATE_ACTIVE, connection.state)
        assertEquals(connection, NovaTelecom.activate(key))
        connection.onDisconnect()
        verify(exactly = 1) { hangUp.send() }
        assertEquals(Connection.STATE_DISCONNECTED, connection.state)
    }

    @Test
    fun `system rejection disconnects and forwards decline once`() {
        val connection = createIncomingConnection()
        connection.onReject()
        connection.onReject()
        connection.onShowIncomingCallUi()
        verify(exactly = 1) { decline.send() }
        verify(exactly = 0) { showIncomingCallUi() }
        assertEquals(Connection.STATE_DISCONNECTED, connection.state)
    }

    @Test
    fun `loss of ringing disconnects even before the notification appears`() {
        val connection = createIncomingConnection()
        NovaTelecom.endRinging(key)
        connection.onShowIncomingCallUi()

        assertEquals(Connection.STATE_DISCONNECTED, connection.state)
        verify(exactly = 0) { showIncomingCallUi() }
    }

    @Test
    fun `late Telecom callbacks cannot affect a new call in the same conversation`() {
        report()
        val oldRequest = request(requests.single())
        NovaTelecom.endRinging(key)
        report()

        NovaTelecom.failed(oldRequest)
        assertNull(NovaTelecom.createConnection(oldRequest))
        val newConnection = NovaTelecom.createConnection(request(requests.last()))!!
        newConnection.onShowIncomingCallUi()
        verify(exactly = 1) { showIncomingCallUi() }
        assertEquals(Connection.STATE_RINGING, newConnection.state)
    }

    @Test
    fun `failed registration shows fallback and leaves no connection to activate`() {
        every { telecom.addNewIncomingCall(any(), any()) } throws IllegalStateException()
        report()
        verify(exactly = 1) { showIncomingCallUi() }
        assertNull(NovaTelecom.activate(key))
    }

    @Test
    fun `incoming extras include the call address so Telecom can match the Connection`() {
        report()
        val extras = requests.single()
        assertEquals(
            NovaTelecom.addressUri(key),
            extras.getParcelable<Uri>(TelecomManager.EXTRA_INCOMING_CALL_ADDRESS)
        )
        assertEquals(key, extras.getBundle(TelecomManager.EXTRA_INCOMING_CALL_EXTRAS)?.getString("nova_call_key"))
    }

    @Test
    fun `a leftover active connection is dropped so the next ring is the only live call`() {
        val stale = createIncomingConnection()
        assertEquals(stale, NovaTelecom.activate(key))
        assertEquals(Connection.STATE_ACTIVE, stale.state)

        report()
        assertEquals(Connection.STATE_DISCONNECTED, stale.state)
        val replacement = NovaTelecom.createConnection(request(requests.last())) as NovaTelecom.NovaConnection
        createdConnection = replacement
        assertEquals(Connection.STATE_RINGING, replacement.state)
    }

    @Test
    fun `endCall by key disconnects an ACTIVE connection after hang-up`() {
        val connection = createIncomingConnection()
        NovaTelecom.activate(key)
        NovaTelecom.endRinging(key)
        assertEquals(Connection.STATE_ACTIVE, connection.state)

        NovaTelecom.endCall(key)
        assertEquals(Connection.STATE_DISCONNECTED, connection.state)
    }

    @Test
    fun `asynchronous registration failure shows fallback once`() {
        report()
        val request = request(requests.single())
        NovaTelecom.failed(request)
        NovaTelecom.failed(request)
        verify(exactly = 1) { showIncomingCallUi() }
        assertNull(NovaTelecom.createConnection(request))
    }

    @Test
    fun `endCall drops the notification actions held by the connection`() {
        val connection = createIncomingConnection()
        NovaTelecom.activate(key)
        NovaTelecom.endCall(key)

        assertEquals(Connection.STATE_DISCONNECTED, connection.state)
        assertNull(callPayload(connection))
        verify(exactly = 0) { answer.send() }
        verify(exactly = 0) { decline.send() }
        verify(exactly = 0) { hangUp.send() }
        verify(exactly = 0) { showIncomingCallUi() }
    }

    @Test
    fun `unbind cleanup drops a disconnected connection and leaves a ringing call answerable`() {
        val disconnected = createIncomingConnection()
        disconnected.setDisconnected(DisconnectCause(DisconnectCause.LOCAL))
        NovaTelecom.releaseUnboundConnections()
        assertNull(callPayload(disconnected))
        assertNull(NovaTelecom.activate(key))
        verify(exactly = 0) { decline.send() }
        verify(exactly = 0) { hangUp.send() }

        report()
        val ringing = NovaTelecom.createConnection(request(requests.last())) as NovaTelecom.NovaConnection
        createdConnection = ringing
        NovaTelecom.releaseUnboundConnections()
        ringing.onAnswer()
        verify(exactly = 1) { answer.send() }
        assertEquals(Connection.STATE_ACTIVE, ringing.state)
        assertNotNull(callPayload(ringing))
    }

    @Test
    fun `destroyed connection service leaves a ringing call answerable`() {
        val connection = createIncomingConnection()
        val service = Robolectric.buildService(NovaCallConnectionService::class.java).create().get()

        service.onDestroy()

        assertEquals(Connection.STATE_RINGING, connection.state)
        assertNotNull(callPayload(connection))
        connection.onAnswer()
        verify(exactly = 1) { answer.send() }
        assertEquals(Connection.STATE_ACTIVE, connection.state)
    }

    // Nova E2E (02.12.2026, Wire-Vergleich Nr. 10): watchdog when Telecom does not call back

    @Test
    fun `no Telecom callback shows the ringing UI after the watchdog delay`() {
        report()
        idleFor(NovaTelecom.INCOMING_UI_WATCHDOG_MS - 1)
        verify(exactly = 0) { showIncomingCallUi() }
        idleFor(1)
        verify(exactly = 1) { showIncomingCallUi() }
        idleFor(NovaTelecom.INCOMING_UI_WATCHDOG_MS)
        verify(exactly = 1) { showIncomingCallUi() }
    }

    @Test
    fun `late Telecom connection after the watchdog still works without a second UI`() {
        report()
        idleFor(NovaTelecom.INCOMING_UI_WATCHDOG_MS)
        verify(exactly = 1) { showIncomingCallUi() }
        val late = NovaTelecom.createConnection(request(requests.single())) as NovaTelecom.NovaConnection
        createdConnection = late
        late.onShowIncomingCallUi()
        verify(exactly = 1) { showIncomingCallUi() }
        late.onAnswer()
        verify(exactly = 1) { answer.send() }
        assertEquals(Connection.STATE_ACTIVE, late.state)
    }

    @Test
    fun `late Telecom failure after the watchdog does not show the UI again`() {
        report()
        idleFor(NovaTelecom.INCOMING_UI_WATCHDOG_MS)
        NovaTelecom.failed(request(requests.single()))
        verify(exactly = 1) { showIncomingCallUi() }
    }

    @Test
    fun `connection without onShowIncomingCallUi gets the ringing UI from the watchdog once`() {
        val connection = createIncomingConnection()
        idleFor(NovaTelecom.INCOMING_UI_WATCHDOG_MS)
        verify(exactly = 1) { showIncomingCallUi() }
        // Telecom asks late: no second full-screen intent.
        connection.onShowIncomingCallUi()
        verify(exactly = 1) { showIncomingCallUi() }
        assertEquals(Connection.STATE_RINGING, connection.state)
        connection.onAnswer()
        verify(exactly = 1) { answer.send() }
    }

    @Test
    fun `normal Telecom callback is not repeated by the watchdog`() {
        val connection = createIncomingConnection()
        connection.onShowIncomingCallUi()
        idleFor(NovaTelecom.INCOMING_UI_WATCHDOG_MS)
        verify(exactly = 1) { showIncomingCallUi() }
    }

    @Test
    fun `ringing that ended before the watchdog shows nothing`() {
        report()
        NovaTelecom.endRinging(key)
        idleFor(NovaTelecom.INCOMING_UI_WATCHDOG_MS)
        verify(exactly = 0) { showIncomingCallUi() }
    }

    @Test
    fun `answered call is not shown again by the watchdog`() {
        val connection = createIncomingConnection()
        NovaTelecom.activate(key)
        idleFor(NovaTelecom.INCOMING_UI_WATCHDOG_MS)
        verify(exactly = 0) { showIncomingCallUi() }
        assertEquals(Connection.STATE_ACTIVE, connection.state)
    }

    @Test
    fun `watchdog of an old request does not touch a new call in the same conversation`() {
        report()
        NovaTelecom.endRinging(key)
        idleFor(NovaTelecom.INCOMING_UI_WATCHDOG_MS - 1000)
        report()
        val newConnection = NovaTelecom.createConnection(request(requests.last())) as NovaTelecom.NovaConnection
        createdConnection = newConnection
        newConnection.onShowIncomingCallUi()
        idleFor(1000) // old watchdog fires
        verify(exactly = 1) { showIncomingCallUi() }
        idleFor(NovaTelecom.INCOMING_UI_WATCHDOG_MS) // new watchdog: UI already shown
        verify(exactly = 1) { showIncomingCallUi() }
    }

    private fun idleFor(millis: Long) = ShadowLooper.idleMainLooper(millis, java.util.concurrent.TimeUnit.MILLISECONDS)

    private fun report() =
        NovaTelecom.reportIncomingCall(context, key, NovaTelecom.IncomingCall("Caller", showIncomingCallUi, answer, decline, hangUp))

    private fun createIncomingConnection(): NovaTelecom.NovaConnection {
        report()
        return (NovaTelecom.createConnection(request(requests.single())) as NovaTelecom.NovaConnection).also {
            createdConnection = it
        }
    }

    private fun request(extras: Bundle) = ConnectionRequest(null, null, extras)

    private fun callPayload(connection: NovaTelecom.NovaConnection): Any? =
        connection.javaClass.getDeclaredField("call").apply { isAccessible = true }.get(connection)
}
