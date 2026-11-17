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
package com.wire.android.notification

import android.content.Context

/**
 * Nova E2E (Joe, Privatsphäre-Plan, gleich wie iOS Übergabe Aufgabe 14): Nachrichtenvorschau in Mitteilungen je Gerät,
 * Standard AUS. Ohne Vorschau zeigen Mitteilungen weder Absender noch Text noch Gruppennamen („Nova E²E – Neue
 * Nachricht“). Die Einstellung bleibt auf diesem Gerät (android:allowBackup=false), ein neues Gerät startet mit AUS.
 */
object NovaNotificationPreview {

    private const val PREFS = "nova_privacy"
    private const val KEY = "notification_preview_enabled"

    /** Im Zweifel AUS: ist die Einstellung nicht lesbar, bleibt der Inhalt verborgen */
    fun isEnabled(context: Context): Boolean =
        runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false) }.getOrDefault(false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, enabled).apply()
    }
}
