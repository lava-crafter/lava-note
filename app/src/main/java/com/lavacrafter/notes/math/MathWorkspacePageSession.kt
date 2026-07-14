package com.lavacrafter.notes.math

import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Shared note-level content for one Math workspace page. */
@Stable
internal class MathWorkspacePageSession {
    val widgets = mutableStateListOf<MathWidget>()
    private val loadMutex = Mutex()
    private val persistMutex = Mutex()
    private var loaded = false

    suspend fun loadOnce(loader: suspend () -> List<MathWidget>): List<MathWidget> = loadMutex.withLock {
        if (!loaded) {
            widgets.clear()
            widgets.addAll(loader())
            loaded = true
        }
        widgets.toList()
    }

    suspend fun <T> persist(snapshot: List<MathWidget>, saver: suspend (List<MathWidget>) -> T): T =
        persistMutex.withLock { saver(snapshot) }
}

@Stable
internal class MathPaneViewportState {
    var scale by mutableStateOf(-1f)
    var offsetX by mutableStateOf(0f)
    var offsetY by mutableStateOf(0f)
}
