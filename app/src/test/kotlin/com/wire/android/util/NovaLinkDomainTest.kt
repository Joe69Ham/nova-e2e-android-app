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

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class NovaLinkDomainTest {

    @Test
    fun `normal link shows its domain`() {
        assertEquals("example.com", NovaLinkDomain.asciiHost("https://Example.com/pfad?x=1"))
    }

    @Test
    fun `lookalike domain with cyrillic letter is shown as punycode`() {
        assertEquals("xn--pypal-4ve.com", NovaLinkDomain.asciiHost("https://pаypal.com/login"))
    }

    @Test
    fun `user info before the at sign does not hide the real domain`() {
        assertEquals("evil.example", NovaLinkDomain.asciiHost("https://bank.de@evil.example/"))
    }
}
