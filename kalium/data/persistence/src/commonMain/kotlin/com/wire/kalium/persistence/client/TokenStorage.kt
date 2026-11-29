/*
 * Wire
 * Copyright (C) 2024 Wire Swiss GmbH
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

package com.wire.kalium.persistence.client

import com.wire.kalium.persistence.kmmSettings.KaliumPreferences
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.random.Random

interface TokenStorage {
    /**
     * to save the token that generated from the service so it can be used to register this token in the server later
     * ex: firebase token
     * the transport here is the type of the token ("GCM,APNS")
     * @return `true` if the stored token changed. Every change increases [NotificationTokenEntity.generation];
     * saving the same token again keeps it.
     */
    fun saveToken(token: String, transport: String, applicationId: String): Boolean

    /**
     * get the saved token with it's type
     */
    fun getToken(): NotificationTokenEntity?
}

@Serializable
data class NotificationTokenEntity(
    @SerialName("token") val token: String,
    @SerialName("transport") val transport: String,
    @SerialName("applicationId") val applicationId: String,
    /** Counts the changes of the stored token, so accounts can tell which token they registered without storing it. */
    @SerialName("generation") val generation: Long = 0,
)

internal class TokenStorageImpl internal constructor(
    private val kaliumPreferences: KaliumPreferences
) : TokenStorage {

    override fun saveToken(token: String, transport: String, applicationId: String): Boolean {
        // An unreadable stored token is simply replaced (SerializationException is an IllegalArgumentException).
        val previous = try {
            getToken()
        } catch (_: IllegalArgumentException) {
            null
        }
        if (previous != null && previous.token == token && previous.transport == transport && previous.applicationId == applicationId) {
            return false
        }
        kaliumPreferences.putSerializable(
            NOTIFICATION_TOKEN,
            NotificationTokenEntity(token, transport, applicationId, generation = nextGeneration(previous)),
            NotificationTokenEntity.serializer()
        )
        return true
    }

    override fun getToken(): NotificationTokenEntity? =
        kaliumPreferences.getSerializable(NOTIFICATION_TOKEN, NotificationTokenEntity.serializer())

    /**
     * Starts at a random value when nothing is stored (first token, or preferences that were wiped), so a generation an
     * account registered earlier is never reused for a different token.
     */
    private fun nextGeneration(previous: NotificationTokenEntity?): Long =
        previous?.generation?.plus(1) ?: Random.nextLong(1, Long.MAX_VALUE / 2)

    private companion object {
        const val NOTIFICATION_TOKEN = "notification_token"
    }

}
