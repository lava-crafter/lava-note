// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.note

import com.lavacrafter.notes.sync.model.ObjectKey

/** The keys of a note's content objects; docs/sync-objects.md describes them. */
sealed interface NoteObjectKey {
    val noteUuid: String

    fun toObjectKey(): ObjectKey

    /** One page: its properties, strokes, images and math. */
    data class Page(override val noteUuid: String, val branchId: String, val pageId: Long) : NoteObjectKey {
        override fun toObjectKey() = ObjectKey(PAGE, "$noteUuid/$branchId/$pageId")
    }

    /** The page order of one branch. */
    data class PageList(override val noteUuid: String, val branchId: String) : NoteObjectKey {
        override fun toObjectKey() = ObjectKey(PAGE_LIST, "$noteUuid/$branchId")
    }

    /** The note's page defaults and branches. */
    data class Meta(override val noteUuid: String) : NoteObjectKey {
        override fun toObjectKey() = ObjectKey(NOTE_META, noteUuid)
    }

    /** The note's math workspace. */
    data class Math(override val noteUuid: String) : NoteObjectKey {
        override fun toObjectKey() = ObjectKey(NOTE_MATH, noteUuid)
    }

    companion object {
        const val PAGE = "page"
        const val PAGE_LIST = "page-list"
        const val NOTE_META = "note-meta"
        const val NOTE_MATH = "note-math"

        /** What [key] names; null for another type of object or an ID that names none of these. */
        fun parse(key: ObjectKey): NoteObjectKey? {
            // A branch ID may hold a '/'; a note UUID and a page ID cannot.
            val note = key.id.substringBefore('/')
            val rest = key.id.substringAfter('/', "")
            if (note.isEmpty()) return null
            val parsed = when (key.type) {
                PAGE -> {
                    val branch = rest.substringBeforeLast('/', "")
                    val page = rest.substringAfterLast('/', "").toLongOrNull()
                    if (branch.isEmpty() || page == null) null else Page(note, branch, page)
                }
                PAGE_LIST -> if (rest.isEmpty()) null else PageList(note, rest)
                NOTE_META -> Meta(note)
                NOTE_MATH -> Math(note)
                else -> null
            }
            return parsed?.takeIf { it.toObjectKey() == key }
        }
    }
}
