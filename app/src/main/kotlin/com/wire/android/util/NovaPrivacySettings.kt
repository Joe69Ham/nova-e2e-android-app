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
package com.wire.android.util

import android.content.Context

/**
 * Nova E2E (Joe, gleich wie iOS Übergabe Aufgabe 15): „Standort in Karten öffnen erlauben“, je Gerät, Standard AUS.
 * Aus: Ein empfangener Standort öffnet keine Karten-App (dort wäre der Ort für Google & Co. sichtbar).
 * An: Öffnen erst nach Bestätigung. Bleibt auf dem Gerät (android:allowBackup=false).
 */
object NovaPrivacySettings {

    private const val PREFS = "nova_privacy"
    private const val KEY_OPEN_IN_MAPS = "allow_open_location_in_maps"

    fun allowsOpenInMaps(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_OPEN_IN_MAPS, false)

    fun setAllowsOpenInMaps(context: Context, allowed: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_OPEN_IN_MAPS, allowed).apply()
    }
}
