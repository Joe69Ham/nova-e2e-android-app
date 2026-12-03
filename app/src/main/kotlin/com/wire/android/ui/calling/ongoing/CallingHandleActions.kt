/*
 * Wire
 * Copyright (C) 2026 Wire Swiss GmbH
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
package com.wire.android.ui.calling.ongoing

internal data class CallingHandleAction(
    val label: String,
    val perform: () -> Boolean,
)

internal class CallingHandleActions(
    val clickLabel: String,
    val onClick: () -> Boolean,
    val custom: List<CallingHandleAction>,
)

/** Klick klappt um. Ausklappen und Einklappen bleiben zusätzlich eigene Aktionen. */
internal fun callingParticipantHandleActions(
    expanded: Boolean,
    expandLabel: String,
    collapseLabel: String,
    expand: () -> Unit,
    collapse: () -> Unit,
): CallingHandleActions = CallingHandleActions(
    clickLabel = if (expanded) collapseLabel else expandLabel,
    onClick = {
        if (expanded) collapse() else expand()
        true
    },
    custom = listOf(
        CallingHandleAction(expandLabel) {
            expand()
            true
        },
        CallingHandleAction(collapseLabel) {
            collapse()
            true
        },
    ),
)
