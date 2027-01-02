// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.TypeConverter

/** Whether a folder and what is in it take part in sync. [stored] is what the database and backups hold; never change it. */
enum class SyncMark(val stored: Int) {
    /** What applies to the parent folder, or to the library root for a top-level folder. */
    FOLLOW(0),
    SYNC(1),
    DO_NOT_SYNC(2),
    ;

    companion object {
        /** A value this version does not know reads as [DO_NOT_SYNC]: what was not sent can still be, but not taken back. */
        fun fromStored(stored: Int): SyncMark = entries.firstOrNull { it.stored == stored } ?: DO_NOT_SYNC
    }
}

internal class SyncMarkConverter {
    @TypeConverter fun toStored(mark: SyncMark): Int = mark.stored
    @TypeConverter fun fromStored(stored: Int): SyncMark = SyncMark.fromStored(stored)
}

/** Settings of the whole library, in one row that exists only once something was set. */
@Entity(tableName = "library_settings")
data class LibrarySettingsEntity(
    @PrimaryKey val id: Int = 0,
    /** Applies to notes in no folder and to top-level folders that follow. Read it through [rootMark]. */
    val rootSyncMark: SyncMark,
    /** When [rootSyncMark] was last set, kept by [LibraryStore]. */
    val rootSyncMarkChangedAt: Long? = null,
)

/** The mark of the library root: [SyncMark.SYNC] only when it was set to that, else [SyncMark.DO_NOT_SYNC]. */
internal val LibrarySettingsEntity?.rootMark: SyncMark
    get() = if (this?.rootSyncMark == SyncMark.SYNC) SyncMark.SYNC else SyncMark.DO_NOT_SYNC
