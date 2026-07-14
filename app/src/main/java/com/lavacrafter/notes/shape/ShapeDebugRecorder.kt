package com.lavacrafter.notes.shape

import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.manager.Stroke

object ShapeDebugRecorder {
    fun isEnabled(fileStore: NoteContentFileStore): Boolean = false

    fun appendSession(
        noteId: Long,
        fileStore: NoteContentFileStore,
        reason: String,
        mode: ShapeToolMode,
        inputStrokes: List<Stroke>,
        recognizedType: RecognizedShapeType?,
        outputStroke: Stroke?,
    ) {
        // Debug recording is opt-in; keep this no-op unless a recorder file is introduced.
    }
}
