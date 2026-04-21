package com.lavacrafter.notes.data

import android.content.Context
import java.io.File

class NoteContentFileStore(private val context: Context) {
    private val notesRoot: File
        get() = File(context.filesDir, "notes")

    fun noteDir(noteId: Long): File = File(notesRoot, noteId.toString())

    fun versionsDir(noteId: Long): File = File(noteDir(noteId), "versions")

    fun versionDir(noteId: Long, versionId: Long): File = File(versionsDir(noteId), versionId.toString())

    fun snapshotFile(noteId: Long): File = File(noteDir(noteId), "snapshot.bin")

    fun operationFile(noteId: Long): File = File(noteDir(noteId), "ops.bin")

    fun mathSnapshotFile(noteId: Long): File = File(noteDir(noteId), "math.bin")

    fun previewFile(noteId: Long): File = File(noteDir(noteId), "preview.png")

    fun ensureNoteDir(noteId: Long): File {
        val directory = noteDir(noteId)
        directory.mkdirs()
        return directory
    }

    fun ensureVersionDir(noteId: Long, versionId: Long): File {
        val directory = versionDir(noteId, versionId)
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

    fun copyCurrentNoteToVersion(noteId: Long, versionId: Long): File {
        val sourceDir = noteDir(noteId)
        val versionDirectory = versionDir(noteId, versionId)
        val tempDir = File(versionsDir(noteId), ".${versionId}.tmp")
        if (tempDir.exists()) {
            tempDir.deleteRecursively()
        }
        if (versionDirectory.exists()) {
            versionDirectory.deleteRecursively()
        }
        if (sourceDir.exists()) {
            copyDirectoryContents(sourceDir, tempDir, excludedNames = setOf("versions"))
        } else {
            tempDir.mkdirs()
        }
        if (!tempDir.renameTo(versionDirectory)) {
            tempDir.copyRecursively(versionDirectory, overwrite = true)
            tempDir.deleteRecursively()
        }
        return versionDirectory
    }

    fun restoreVersionToNote(noteId: Long, versionId: Long): File {
        val sourceDir = versionDir(noteId, versionId)
        require(sourceDir.exists()) { "Version snapshot not found for noteId=$noteId versionId=$versionId" }
        val targetDir = ensureNoteDir(noteId)
        deleteChildrenExcept(targetDir, excludedNames = setOf("versions"))
        copyDirectoryContents(sourceDir, targetDir)
        return targetDir
    }

    fun copyVersionToNewNote(sourceNoteId: Long, versionId: Long, targetNoteId: Long): File {
        val sourceDir = versionDir(sourceNoteId, versionId)
        require(sourceDir.exists()) { "Version snapshot not found for noteId=$sourceNoteId versionId=$versionId" }
        val targetDir = ensureNoteDir(targetNoteId)
        copyDirectoryContents(sourceDir, targetDir)
        return targetDir
    }

    private fun copyDirectoryContents(sourceDir: File, targetDir: File, excludedNames: Set<String> = emptySet()) {
        targetDir.mkdirs()
        sourceDir.listFiles()?.forEach { child ->
            if (child.name in excludedNames) {
                return@forEach
            }
            val targetChild = File(targetDir, child.name)
            if (child.isDirectory) {
                copyDirectoryContents(child, targetChild, excludedNames)
            } else if (child.isFile) {
                child.copyTo(targetChild, overwrite = true)
            }
        }
    }

    private fun deleteChildrenExcept(directory: File, excludedNames: Set<String>) {
        directory.listFiles()?.forEach { child ->
            if (child.name !in excludedNames) {
                child.deleteRecursively()
            }
        }
    }
}
