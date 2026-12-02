// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ProfileNativeModelFileSnapshotTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun note(): File = File(temporary.root, "com.lavacrafter.notes.profile/files/notes/1").apply {
        resolve("branches/main").mkdirs()
        resolve("branches/main/manifest.bin").writeBytes(byteArrayOf(1, 2, 3))
        resolve("branches.bin").writeBytes(byteArrayOf(4))
        resolve("pdf/document").apply { requireNotNull(parentFile).mkdirs(); writeBytes(byteArrayOf(5, 6)) }
    }

    @Test fun captureHashesFilesAndVerifyDetectsChanges() {
        val dir = note()
        val snapshot = ProfileNativeModelFileSnapshot.capture(dir)
        assertEquals("3:039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81", snapshot["branches/main/manifest.bin"])
        assertEquals(ProfileNativeModelFileSnapshot.digest(snapshot), ProfileNativeModelFileSnapshot.digest(snapshot.toSortedMap()))
        assertTrue(ProfileNativeModelFileSnapshot.verify(dir, snapshot))
        dir.resolve("branches.bin").writeBytes(byteArrayOf(9))
        assertFalse(ProfileNativeModelFileSnapshot.verify(dir, snapshot))
    }

    @Test fun rejectsWrongRootSentinelsAndTransactionFiles() {
        val dir = note()
        assertTrue(runCatching { ProfileNativeModelFileSnapshot.capture(File(dir.parentFile, "2")) }.isFailure)
        File(dir, ".pending").writeText("partial")
        assertTrue(runCatching { ProfileNativeModelFileSnapshot.capture(dir) }.isFailure)
        File(dir, ".pending").delete()
        dir.resolve("page_transactions").mkdir()
        dir.resolve("page_transactions/txn").writeText("x")
        assertTrue(runCatching { ProfileNativeModelFileSnapshot.capture(dir) }.isFailure)
    }

    @Test fun rejectsEmptyAndOversizedFiles() {
        val empty = File(temporary.root, "com.lavacrafter.notes.profile/files/notes/2").apply { mkdirs() }
        assertTrue(runCatching { ProfileNativeModelFileSnapshot.capture(empty) }.isFailure)
        val dir = note()
        java.io.RandomAccessFile(dir.resolve("oversized"), "rw").use { it.setLength(64L * 1024 * 1024 + 1) }
        assertTrue(runCatching { ProfileNativeModelFileSnapshot.capture(dir) }.isFailure)
    }

    @Test fun snapshotRejectsAddedMissingAndRecoverySuffixFiles() {
        val dir = note()
        val snapshot = ProfileNativeModelFileSnapshot.capture(dir)
        dir.resolve("extra").writeText("x")
        assertFalse(ProfileNativeModelFileSnapshot.verify(dir, snapshot))
        dir.resolve("extra").delete()
        dir.resolve("pdf/document").delete()
        assertThrows(IllegalArgumentException::class.java) { ProfileNativeModelFileSnapshot.capture(dir) }
        dir.resolve("pdf/document").writeText("x")
        dir.resolve("branches/main/page_legacy_sync.pending").writeText("x")
        assertThrows(IllegalArgumentException::class.java) { ProfileNativeModelFileSnapshot.capture(dir) }
    }

    @Test fun snapshotsAreBoundedAndRejectUnsafePathsAndTransactions() {
        val original = ProfileNativeModelFileSnapshot.capture(note())
        for (path in listOf("../escape", "pdf/a\tb", "pdf/a\\b", "manifest.bin.new", "page_transactions/1")) {
            assertThrows(IllegalArgumentException::class.java) {
                ProfileNativeModelFileSnapshot.digest(original + (path to "1:${"a".repeat(64)}"))
            }
        }
        val big = original + (1..3).associate { "big-$it" to "67108864:${"a".repeat(64)}" }
        assertThrows(IllegalArgumentException::class.java) { ProfileNativeModelFileSnapshot.digest(big) }
        val many = original + (1..2049).associate { "file-$it" to "0:${"a".repeat(64)}" }
        assertThrows(IllegalArgumentException::class.java) { ProfileNativeModelFileSnapshot.digest(many) }
    }

    @Test fun rejectsSymlinkedContentAndNonProfileRoots() {
        val dir = note()
        java.nio.file.Files.createSymbolicLink(dir.resolve("alias").toPath(), dir.resolve("branches.bin").toPath())
        assertThrows(IllegalArgumentException::class.java) { ProfileNativeModelFileSnapshot.capture(dir) }
        val release = File(temporary.root, "com.lavacrafter.notes/files/notes/1").apply { mkdirs() }
        assertThrows(IllegalArgumentException::class.java) { ProfileNativeModelFileSnapshot.capture(release) }
    }

    @Test fun digestUsesDeterministicJavaStringOrderingForUnicodeNames() {
        val snapshot = ProfileNativeModelFileSnapshot.capture(note()) + mapOf(
            "extra/\uE000" to "0:${"a".repeat(64)}", "extra/\uD83D\uDE00" to "0:${"b".repeat(64)}")
        val ordered = listOf("branches.bin", "branches/main/manifest.bin", "extra/\uD83D\uDE00", "extra/\uE000", "pdf/document")
        val text = ordered.joinToString("\n") { "$it\t${snapshot.getValue(it)}" }
        val expected = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        assertEquals(expected, ProfileNativeModelFileSnapshot.digest(snapshot))
    }
}
