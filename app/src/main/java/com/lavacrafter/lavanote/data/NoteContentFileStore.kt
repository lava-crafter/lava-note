/*
Copyright 2026 The Lava Note Authors

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/
package com.lavacrafter.lavanote.data

import android.content.Context
import java.io.File

class NoteContentFileStore(private val context: Context) {
    private val notesRoot: File
        get() = File(context.filesDir, "notes")

    fun noteDir(noteId: Long): File = File(notesRoot, noteId.toString())

    fun snapshotFile(noteId: Long): File = File(noteDir(noteId), "snapshot.bin")

    fun operationFile(noteId: Long): File = File(noteDir(noteId), "ops.bin")

    fun previewFile(noteId: Long): File = File(noteDir(noteId), "preview.png")

    fun ensureNoteDir(noteId: Long): File {
        val directory = noteDir(noteId)
        directory.mkdirs()
        return directory
    }

    fun deleteNoteFiles(noteId: Long) {
        noteDir(noteId).deleteRecursively()
    }

    fun copyNoteFiles(sourceNoteId: Long, targetNoteId: Long) {
        val sourceDir = noteDir(sourceNoteId)
        if (!sourceDir.exists()) {
            return
        }
        val targetDir = ensureNoteDir(targetNoteId)
        sourceDir.listFiles()?.forEach { file ->
            if (file.isFile) {
                file.copyTo(File(targetDir, file.name), overwrite = true)
            }
        }
    }
}
