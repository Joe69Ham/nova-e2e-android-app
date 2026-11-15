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

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.wire.android.R
import com.wire.kalium.logic.data.id.QualifiedID
import org.json.JSONObject

/**
 * Nova E2E: Abzeichen-Liste wie in der Web-App (Deploy-Wert `NOVA_DISPLAY_NAMES`, `util/novaDisplayName.ts`).
 * Schlüssel `"<Benutzer-ID>@<Domain>"`. Übernommen wird nur das Abzeichen, nicht der Anzeigename.
 */
object NovaDisplayNames {

    /** Schalter: `false` blendet alle Admin-Abzeichen aus (nichts wird gelöscht). */
    const val SHOW_BADGES = true

    /** Identisch mit dem Web-Wert `NOVA_DISPLAY_NAMES`. */
    const val NOVA_DISPLAY_NAMES_JSON =
        """{"ac2f98af-e9ff-4091-b7f1-c77efb60f693@e2e.novaos.cloud":{"name":"JØɆ Ⱨ₳₥₥ØɄĐ","badge":"admin"}}"""

    private data class Entry(val id: String, val domain: String, val badge: String?)

    private val entries: List<Entry> by lazy {
        runCatching {
            val json = JSONObject(NOVA_DISPLAY_NAMES_JSON)
            json.keys().asSequence().mapNotNull { key ->
                val value = json.optJSONObject(key) ?: return@mapNotNull null
                val at = key.lastIndexOf('@')
                val id = (if (at >= 0) key.substring(0, at) else key).trim().lowercase()
                val domain = if (at >= 0) key.substring(at + 1).trim().lowercase() else ""
                Entry(id = id, domain = domain, badge = value.optString("badge").takeIf { it.isNotEmpty() })
            }.toList()
        }.getOrDefault(emptyList())
    }

    /**
     * Wie `novaDisplayName.ts`: ID klein geschrieben; Treffer bei gleicher ID und (Eintrags-Domain leer ODER
     * Benutzer-Domain leer ODER gleich, ohne Groß-/Kleinschreibung).
     */
    fun isAdmin(userId: String?, domain: String?): Boolean {
        if (!SHOW_BADGES) return false
        val id = userId?.trim()?.lowercase().orEmpty()
        if (id.isEmpty()) return false
        val userDomain = domain?.trim()?.lowercase().orEmpty()
        return entries.any { entry ->
            entry.badge == "admin" && entry.id == id &&
                (entry.domain.isEmpty() || userDomain.isEmpty() || entry.domain == userDomain)
        }
    }

    fun isAdmin(qualifiedId: QualifiedID?): Boolean = isAdmin(qualifiedId?.value, qualifiedId?.domain)
}

/**
 * Nova E2E: Admin-Abzeichen wie in der Web-App (`NovaAdminBadge.tsx`): 16 × 16, 6 dp Abstand links vom Namen,
 * Bedienungshilfe-Text „Nova E²E Admin“.
 */
@Composable
fun NovaAdminBadge(modifier: Modifier = Modifier) {
    Image(
        painter = painterResource(id = R.drawable.nova_admin_badge),
        contentDescription = "Nova E²E Admin",
        modifier = modifier
            .padding(start = 6.dp)
            .size(16.dp)
    )
}
