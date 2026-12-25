// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lavacrafter.notes.R
import com.lavacrafter.notes.data.FolderEntity
import com.lavacrafter.notes.library.FolderHierarchy
import com.lavacrafter.notes.ui.design.component.LavaSegment
import com.lavacrafter.notes.ui.design.component.LavaSegmentedSelector

/** Whether a search in a folder looks in the whole library or only [here]. */
@Composable
internal fun LibrarySearchScope(here: Boolean, onHereChange: (Boolean) -> Unit) {
    LavaSegmentedSelector(
        options = listOf(false to R.string.home_search_scope_all, true to R.string.home_search_scope_folder).map { (value, label) ->
            LavaSegment(value, stringResource(label), maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        selected = here,
        onSelectionChange = onHereChange,
        modifier = Modifier.padding(horizontal = 16.dp).widthIn(max = 360.dp).fillMaxWidth(),
        optionModifier = { Modifier.testTag(if (it) "library-search-here" else "library-search-all") },
    )
}

/** The names from [root] down to [folderId], null being [root] itself. */
internal fun FolderHierarchy.pathText(root: String, folderId: Long?): String {
    val folder = folderId?.let(::folder) ?: return root
    return (listOf(root) + (ancestors(folder.id) + folder).map(FolderEntity::name)).joinToString(" / ")
}
