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

import java.net.IDN
import java.net.URI

/**
 * Nova E2E (wie iOS Übergabe Aufgabe 16): echte Domain eines Links in ASCII-Form (IDN als Punycode), damit
 * Doppelgänger-Adressen (z. B. kyrillisches „а“ in „pаypal.com“) im Link-Dialog sichtbar werden.
 */
object NovaLinkDomain {

    fun asciiHost(link: String): String? {
        val host = runCatching { URI(link).host }.getOrNull()
            ?: Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://([^/?#:@]+@)?([^/?#:]+)").find(link)?.groupValues?.get(2)
            ?: return null
        return runCatching { IDN.toASCII(host, IDN.ALLOW_UNASSIGNED) }.getOrDefault(host).lowercase()
    }
}
