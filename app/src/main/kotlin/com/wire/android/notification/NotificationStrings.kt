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
import android.content.res.Configuration
import android.content.res.Resources
import androidx.annotation.StringRes

/**
 * Notification text must follow the **device** language. An injected Application/Service context can
 * keep a stale or wrapped configuration (German resources on an English emulator), which is how
 * "Nova E²E Dienst wird ausgeführt" and "Neue Nachricht" appeared next to English notifications.
 */
fun Context.withSystemLocale(): Context {
    val config = Configuration(resources.configuration)
    config.setLocales(Resources.getSystem().configuration.locales)
    return createConfigurationContext(config)
}

fun Context.notificationString(@StringRes id: Int): String = withSystemLocale().getString(id)

fun Context.notificationString(@StringRes id: Int, vararg formatArgs: Any): String =
    withSystemLocale().getString(id, *formatArgs)
