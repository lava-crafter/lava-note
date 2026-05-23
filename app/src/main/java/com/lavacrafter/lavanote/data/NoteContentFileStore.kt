package com.lavacrafter.notes.data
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


import android.content.Context
import java.io.File

class NoteContentFileStore(private val context: Context) {
    private val notesRoot: File
        get() = File(context.filesDir, "notes")

    fun noteDir(noteId: Long): File = File(notesRoot, noteId.toString())

    fun snapshotFile(noteId: Long): File = File(noteDir(noteId), "snapshot.bin")

    fun operationFile(noteId: Long): File = File(noteDir(noteId), "ops.bin")

    fun mathSnapshotFile(noteId: Long): File = File(noteDir(noteId), "math.bin")

    fun pageContentFile(noteId: Long): File = File(noteDir(noteId), "page_content.bin")

    fun imageObjectFile(noteId: Long): File = File(noteDir(noteId), "image_objects.bin")

    fun pdfAnnotationSetFile(noteId: Long): File = File(noteDir(noteId), "pdf_annotation_sets.bin")

    fun pdfAnnotationSetDir(noteId: Long, annotationSetId: String): File {
        return File(File(noteDir(noteId), "annotation_sets"), annotationSetId.sanitizePathSegment())
    }

    fun pdfAnnotationSetSnapshotFile(noteId: Long, annotationSetId: String): File {
        return File(pdfAnnotationSetDir(noteId, annotationSetId), "snapshot.bin")
    }

    fun pdfAnnotationSetOperationFile(noteId: Long, annotationSetId: String): File {
        return File(pdfAnnotationSetDir(noteId, annotationSetId), "ops.bin")
    }

    fun pdfAnnotationSetMathSnapshotFile(noteId: Long, annotationSetId: String): File {
        return File(pdfAnnotationSetDir(noteId, annotationSetId), "math.bin")
    }

    fun pdfAnnotationSetImageObjectFile(noteId: Long, annotationSetId: String): File {
        return File(pdfAnnotationSetDir(noteId, annotationSetId), "image_objects.bin")
    }

    fun previewFile(noteId: Long): File = File(noteDir(noteId), "preview.png")

    fun pdfAssetsDir(noteId: Long): File = File(noteDir(noteId), "pdf")

    fun imageAssetsDir(noteId: Long): File = File(noteDir(noteId), "images")

    fun ensurePdfAssetsDir(noteId: Long): File {
        val directory = pdfAssetsDir(noteId)
        directory.mkdirs()
        return directory
    }

    fun ensureImageAssetsDir(noteId: Long): File {
        val directory = imageAssetsDir(noteId)
        directory.mkdirs()
        return directory
    }

    fun ensurePdfAnnotationSetDir(noteId: Long, annotationSetId: String): File {
        val directory = pdfAnnotationSetDir(noteId, annotationSetId)
        directory.mkdirs()
        return directory
    }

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
            val target = File(targetDir, file.name)
            if (file.isDirectory) {
                file.copyRecursively(target = target, overwrite = true)
            } else if (file.isFile) {
                file.copyTo(target, overwrite = true)
            }
        }
    }
}

private fun String.sanitizePathSegment(): String {
    return replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "unnamed" }
}
