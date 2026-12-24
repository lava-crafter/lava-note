// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.library.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable

@Stable
class NoteBrowserExpansionState {
    internal var opened by mutableStateOf(emptyList<Long>())
    internal var closed by mutableStateOf(emptyList<Long>())
    internal var paths by mutableStateOf(emptyMap<String, List<Long>>())
    internal var active: String? = null

    fun update(notePaths: Map<String, List<Long>>, activeNoteId: String?, activationKey: String? = activeNoteId) {
        val reveal = notePaths.filter { (id, path) ->
            paths[id] != path || (active != activationKey && id == activeNoteId)
        }.values.flatten().toSet()
        paths = notePaths
        active = activationKey
        closed = closed - reveal
    }

    fun isExpanded(id: Long): Boolean = id !in closed && (id in opened || paths.values.any { id in it })

    fun toggle(id: Long) {
        if (isExpanded(id)) {
            closed = (closed + id).distinct()
            opened = opened - id
        } else {
            opened = (opened + id).distinct()
            closed = closed - id
        }
    }

    fun expand(ids: Collection<Long>) {
        opened = (opened + ids).distinct()
        closed = closed - ids.toSet()
    }

    companion object {
        val Saver = mapSaver(
            save = { state -> buildMap<String, Any> {
                put("opened", state.opened)
                put("closed", state.closed)
                state.active?.let { put("active", it) }
                state.paths.forEach { (id, path) -> put("path:$id", path) }
            } },
            restore = { saved -> NoteBrowserExpansionState().apply {
                @Suppress("UNCHECKED_CAST")
                opened = saved["opened"] as List<Long>
                @Suppress("UNCHECKED_CAST")
                closed = saved["closed"] as List<Long>
                active = saved["active"] as? String
                @Suppress("UNCHECKED_CAST")
                paths = saved.filterKeys { it.startsWith("path:") }.mapKeys { it.key.removePrefix("path:") } as Map<String, List<Long>>
            } },
        )
    }
}

@Composable
fun rememberNoteBrowserExpansionState(): NoteBrowserExpansionState =
    rememberSaveable(saver = NoteBrowserExpansionState.Saver) { NoteBrowserExpansionState() }

@Composable
fun rememberWorkspaceNoteBrowserExpansionState(workspaceId: String): NoteBrowserExpansionState {
    val states = rememberSaveable(saver = mapSaver<MutableMap<String, NoteBrowserExpansionState>>(
        save = { states -> states.mapValues { (_, state) -> with(NoteBrowserExpansionState.Saver) { save(state) }!! } },
        restore = { saved -> saved.mapValues { (_, value) ->
            NoteBrowserExpansionState.Saver.restore(requireNotNull(value))!!
        }.toMutableMap() },
    )) { mutableMapOf() }
    return states.getOrPut(workspaceId) { NoteBrowserExpansionState() }
}
