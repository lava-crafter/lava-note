// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library

import com.lavacrafter.notes.app.TRASH_RETENTION_MILLIS

private const val DAY_MILLIS = 24L * 60 * 60 * 1000

/**
 * The days until something deleted at [deletedAt] goes for good, a part of a day counting as one. 0 when its time is
 * over: the next start of the app deletes it. A clock that was set back does not add days.
 */
internal fun trashDaysLeft(deletedAt: Long, now: Long): Int {
    val left = (deletedAt + TRASH_RETENTION_MILLIS - now).coerceIn(0L, TRASH_RETENTION_MILLIS)
    return ((left + DAY_MILLIS - 1) / DAY_MILLIS).toInt()
}
