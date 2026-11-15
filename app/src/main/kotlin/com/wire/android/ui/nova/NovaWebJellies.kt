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

import android.annotation.SuppressLint
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

/**
 * Nova E2E: welche Quallen gezeigt werden. Das Design kommt aus der Web-App (Joe, 15.11.2026): Standard sind die
 * Zeichen-Quallen der Web-App (`novaAsciiJellies`, lokal eingebettet unter assets/nova-web). Die selbst gezeichnete
 * Variante `NovaJellyfishBackground` bleibt im Code, ist aber abgeschaltet.
 */
object NovaJelliesStyle {
    const val USE_WEB_JELLIES = true
}

/** Modus wie in der Web-App: Anmeldung (`NovaBackdrop.tsx`), Ladebildschirm (`AppLoader.tsx`), Chat (`NovaChatJellies.tsx`). */
enum class NovaJelliesMode(val fragment: String) { AUTH("auth"), LOADER("loader"), CHAT("chat") }

private const val PAGE = "file:///android_asset/nova-web/nova-jellies.html"

/**
 * Zeigt die Zeichen-Quallen der Nova-E2E-Web-App in einer lokal geladenen, durchsichtigen WebView.
 * Code, Farben, Tempo und Verteilung stammen unverändert aus der Web-App (siehe assets/nova-web/QUELLE.md).
 * Netzwerk ist gesperrt: `blockNetworkLoads`, jede Anfrage außerhalb der eingebetteten Dateien wird leer beantwortet,
 * und die Seite selbst verbietet per Content-Security-Policy alle Netzwerkzugriffe.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun NovaWebJellies(mode: NovaJelliesMode, modifier: Modifier = Modifier) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val webViewRef = remember { arrayOfNulls<WebView>(1) }
    AndroidView(
        modifier = modifier,
        factory = { context ->
            WebView(context).apply {
                webViewRef[0] = this
                // volle Größe, sonst rechnet die Seite mit der Inhaltshöhe 0 (html/body height: 100%)
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                setBackgroundColor(Color.TRANSPARENT)
                isClickable = false
                isFocusable = false
                isLongClickable = false
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                setOnTouchListener { _, _ -> false }
                settings.apply {
                    javaScriptEnabled = true
                    blockNetworkLoads = true
                    blockNetworkImage = true
                    allowFileAccess = true
                    allowContentAccess = false
                    domStorageEnabled = false
                    databaseEnabled = false
                    setGeolocationEnabled(false)
                    mediaPlaybackRequiresUserGesture = true
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                        !request.url.toString().startsWith("file:///android_asset/nova-web/")

                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                        if (request.url.toString().startsWith("file:///android_asset/nova-web/")) {
                            null
                        } else {
                            WebResourceResponse("text/plain", "utf-8", null)
                        }
                }
                loadUrl("$PAGE#${mode.fragment}")
            }
        }
    )
    // Wie in der Web-App: im Hintergrund pausieren (die Seite stoppt bei verdeckter Seite selbst)
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> webViewRef[0]?.onPause()
                Lifecycle.Event.ON_RESUME -> webViewRef[0]?.onResume()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            webViewRef[0]?.destroy()
        }
    }
}
