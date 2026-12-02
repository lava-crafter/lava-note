// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import java.io.File
import java.io.FileInputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest

/** Read-only inventory of one isolated profile note directory. Concurrent transient changes cannot be proven absent. */
internal object ProfileNativeModelFileSnapshot {
    private const val MAX_FILES = 2048
    private const val MAX_FILE = 64L * 1024 * 1024
    private const val MAX_TOTAL = 128L * 1024 * 1024

    fun capture(noteDir: File): Map<String, String> {
        validateRoot(noteDir)
        val root = noteDir.canonicalFile // Android may alias /data/user/0 above the app directory.
        val before = inventory(root)
        val beforeSizes = before.mapValues { it.value.length() }
        require(before.isNotEmpty()) { "Empty note directory" }
        require("branches/main/manifest.bin" in before && "branches.bin" in before && before.keys.any { it.startsWith("pdf/") }) {
            "Note directory is missing required model files"
        }
        val result = linkedMapOf<String, String>()
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        for ((path, file) in before) {
            val expectedLength = beforeSizes.getValue(path)
            require(expectedLength <= MAX_FILE) { "File exceeds size limit: $path" }
            total += expectedLength
            require(total <= MAX_TOTAL) { "Note directory exceeds size limit" }
            val md = MessageDigest.getInstance("SHA-256")
            var count = 0L
            FileInputStream(file).use { input ->
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    count += n
                    require(count <= MAX_FILE && count <= expectedLength) { "File changed while reading: $path" }
                    md.update(buffer, 0, n)
                }
            }
            require(count == expectedLength && file.length() == expectedLength) { "File changed while reading: $path" }
            result[path] = "$count:${md.digest().hex()}"
        }
        require(inventory(root).mapValues { it.value.length() } == beforeSizes) {
            "Note directory changed while capturing"
        }
        return result
    }

    fun digest(snapshot: Map<String, String>): String {
        require(snapshot.size <= MAX_FILES)
        var total = 0L
        snapshot.forEach { (path, value) ->
            validatePath(path)
            require(!path.split('/').contains("page_transactions")) { "Transaction files are unsupported" }
            val match = Regex("([0-9]+):([0-9a-f]{64})").matchEntire(value)
                ?: throw IllegalArgumentException("Invalid snapshot value")
            val size = match.groupValues[1].toLongOrNull() ?: throw IllegalArgumentException("Invalid snapshot size")
            require(size <= MAX_FILE)
            total += size
            require(total <= MAX_TOTAL)
        }
        require("branches/main/manifest.bin" in snapshot && "branches.bin" in snapshot && snapshot.keys.any { it.startsWith("pdf/") }) {
            "Snapshot is missing required model files"
        }
        val text = snapshot.toSortedMap().entries.joinToString("\n") { "${it.key}\t${it.value}" }
        return sha256(text.toByteArray(StandardCharsets.UTF_8))
    }

    fun verify(noteDir: File, expected: Map<String, String>): Boolean {
        digest(expected)
        return capture(noteDir) == expected
    }

    private fun validateRoot(root: File) {
        val absolute = root.absoluteFile
        val normalized = absolute.toPath().normalize().toFile()
        require(absolute == normalized) { "Non-normalized note directory" }
        val parent = root.canonicalFile.parentFile
        require(parent?.name == "notes" && parent.parentFile?.name == "files" &&
            parent.parentFile?.parentFile?.name == "com.lavacrafter.notes.profile" &&
            root.name.matches(Regex("[1-9][0-9]*"))) { "Not an isolated profile note directory" }
        var cursor: File? = absolute
        while (cursor != null) {
            require(!Files.isSymbolicLink(cursor.toPath())) { "Symlink in note directory ancestry" }
            if (cursor.name == "com.lavacrafter.notes.profile") break
            cursor = cursor.parentFile
        }
        require(root.isDirectory)
    }

    private fun inventory(root: File): Map<String, File> {
        val found = sortedMapOf<String, File>()
        var entries = 0
        fun walk(dir: File, prefix: String) {
            val children = dir.listFiles() ?: throw IllegalArgumentException("Cannot list directory")
            for (child in children) {
                require(++entries <= MAX_FILES * 2) { "Too many note entries" }
                require(!Files.isSymbolicLink(child.toPath()) && child.canonicalFile == child.absoluteFile) { "Symlink or aliased entry" }
                val path = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                validatePath(path)
                if (child.isDirectory) walk(child, path)
                else {
                    require(child.isFile) { "Non-regular entry" }
                    if (path.split('/').contains("page_transactions")) require(false) { "Transaction files are unsupported" }
                    found[path] = child
                    require(found.size <= MAX_FILES) { "Too many files" }
                }
            }
        }
        walk(root, "")
        return found
    }

    private fun validatePath(path: String) {
        require(path.isNotEmpty() && path.length <= 512 && !path.startsWith('/') &&
            !path.contains('\\') && !path.contains('\t') && !path.contains('\n') && !path.contains('\r') &&
             path.split('/').none { it.isEmpty() || it == "." || it == ".." }) { "Unsafe snapshot path" }
        require(path.split('/').none { segment -> listOf(".pending", ".new", ".bak", ".tmp").any { segment.endsWith(it) } }) {
            "Recovery sentinel present"
        }
        val bytes = path.toByteArray(StandardCharsets.UTF_8)
        require(String(bytes, StandardCharsets.UTF_8) == path) { "Invalid UTF-8 path" }
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
