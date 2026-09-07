package com.lavacrafter.notes.library

import com.lavacrafter.notes.data.HomeLanding

/** Synthetic library selections; persisted folder ids are always non-negative. */
const val RECENT_FOLDER_ID = -1L
const val TRASH_FOLDER_ID = -2L
const val HOME_FOLDER_ID = -3L

internal fun HomeLanding.toLibrarySelectionId(): Long? = when (this) {
    HomeLanding.HOME_FOLDER -> HOME_FOLDER_ID
    HomeLanding.ALL_NOTES -> null
    HomeLanding.RECENT_NOTES -> RECENT_FOLDER_ID
}
