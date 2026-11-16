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

package com.wire.android.ui.nova

import android.content.Context
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.work.ListenableWorker
import androidx.work.Worker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import com.wire.android.R
import com.wire.android.ui.theme.WireColorSchemeTypes
import com.wire.android.ui.theme.WireTheme
import com.wire.android.ui.theme.wireColorScheme
import com.wire.android.ui.theme.wireTypography

/**
 * Nova E2E: 32-Bit-Geräte werden nicht unterstützt (Joe 16.11.2026).
 *
 * Wires core-crypto bricht auf reinen 32-Bit-Geräten (armeabi-v7a) mit einem Rust-Abort (SIGABRT in
 * libcore_crypto_ffi) ab, sobald eine MLS-1:1-Unterhaltung eingerichtet wird; die App startet dann
 * immer wieder neu und bleibt bei „Bitte warten, bis die App synchronisiert ist“ hängen.
 *
 * Auf Geräten ohne 64-Bit-ABI startet die App deshalb weder Kalium-Sync noch core-crypto, sondern
 * zeigt nur [NovaUnsupportedDeviceScreen]. Die 32-Bit-Bibliotheken bleiben im APK, damit statt eines
 * Installationsfehlers diese Meldung erscheint.
 *
 * Schalter [BLOCK_32_BIT] = false stellt das alte Verhalten wieder her.
 */
object NovaDeviceSupport {

    /** true = reine 32-Bit-Geräte sperren; false = altes Verhalten (App startet normal). */
    const val BLOCK_32_BIT = true

    /** Das Gerät hat mindestens eine 64-Bit-ABI. */
    val isSupported: Boolean
        get() = Build.SUPPORTED_64_BIT_ABIS.isNotEmpty()

    /** Kalium/core-crypto/Sync dürfen auf diesem Gerät nicht starten. */
    val isBlocked: Boolean
        get() = BLOCK_32_BIT && !isSupported
}

/**
 * Nova E2E: WorkManager-Fabrik für gesperrte Geräte. Jeder (auch früher eingeplante) Worker wird durch
 * einen leeren Worker ersetzt, damit im Hintergrund weder Kalium noch core-crypto angefasst werden.
 */
internal object NovaUnsupportedDeviceWorkerFactory : WorkerFactory() {
    override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker =
        NovaUnsupportedDeviceWorker(appContext, workerParameters)
}

internal class NovaUnsupportedDeviceWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result = Result.success()
}

/** Nova E2E: Vollbild-Meldung „Dieses Gerät wird nicht unterstützt“ (dunkles App-Farbschema, Nova-Schild). */
@Composable
fun NovaUnsupportedDeviceScreen() {
    WireTheme(baseColorScheme = WireColorSchemeTypes.dark) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.wireColorScheme.background)
                .safeDrawingPadding()
                .padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            NovaShield(modifier = Modifier.size(72.dp))
            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = stringResource(id = R.string.nova_unsupported_device_title),
                style = MaterialTheme.wireTypography.title01,
                color = MaterialTheme.wireColorScheme.onBackground,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(id = R.string.nova_unsupported_device_text),
                style = MaterialTheme.wireTypography.body01,
                color = MaterialTheme.wireColorScheme.secondaryText,
                textAlign = TextAlign.Center
            )
        }
    }
}
