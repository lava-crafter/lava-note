// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProfileFrozenMemoryFixtureTest {
    @get:Rule val folder = TemporaryFolder()
    private fun cache() = folder.newFolder("com.lavacrafter.notes.profile", "cache")
    private fun identity(pid: Any = 12, ticks: Any = "123") = mapOf("processId" to pid, "processStartTicks" to ticks)
    private fun prepare(cache: File, id: Map<String, Any> = identity()) = ProfileFrozenMemoryFixture.prepare(cache, id)
    private fun absent(cache: File) = assertFalse(File(cache, "phase41c-memory-v2-metadata.json").exists())
    private fun sha(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    @Test fun rejectsMissingAndCorruptPdfWithoutPublishingMetadata() {
        val cache = cache()
        try { prepare(cache); fail("missing PDF") } catch (_: IllegalArgumentException) { }
        absent(cache)
        File(cache, "phase41c-memory-v2.pdf").writeBytes(byteArrayOf(1, 2, 3))
        try { prepare(cache); fail("short PDF") } catch (_: IllegalArgumentException) { }
        absent(cache)
    }

    @Test fun rejectsBadCacheAndProcessIdentity() {
        val bad = folder.newFolder("wrong", "cache")
        try { prepare(bad); fail("path") } catch (_: IllegalArgumentException) { }
        val cache = cache()
        for (id in listOf(identity(0), identity(true), identity(12, ""), identity(12, "-2"), identity(12, "12x"))) {
            try { prepare(cache, id); fail("identity $id") } catch (_: IllegalArgumentException) { }
        }
        absent(cache)
    }

    @Test fun rejectsSameSizeCorruptionWithoutReplacingExistingMetadata() {
        val cache = cache()
        java.io.RandomAccessFile(File(cache, "phase41c-memory-v2.pdf"), "rw").use {
            it.setLength(38_640_614L)
        }
        val metadata = File(cache, "phase41c-memory-v2-metadata.json")
        metadata.writeText("previous verified record")
        try { prepare(cache); fail("same-size corruption") } catch (_: IllegalArgumentException) { }
        assertEquals("previous verified record", metadata.readText())
        assertFalse(File(cache, metadata.name + ".tmp").exists())
    }

    @Test fun copiesFrozenArtifactAndRewritesIdentityWithoutChangingBytes() {
        val cache = cache()
        val fixture = generateSequence(File(requireNotNull(System.getProperty("user.dir"))).canonicalFile) { it.parentFile }
            .take(4).map { File(it, "tools/device-test/fixtures/phase41c-memory-v2/phase41c-memory-v2.pdf") }
            .firstOrNull { it.isFile } ?: throw AssertionError("Frozen fixture not found within three ancestors")
        fixture.copyTo(File(cache, "phase41c-memory-v2.pdf"))
        val artifact = File(cache, "phase41c-memory-v2.pdf")
        val originalSha = sha(artifact)
        val first = prepare(cache, identity(321, "456"))
        val saved = JSONObject(File(cache, "phase41c-memory-v2-metadata.json").readText())
        assertEquals(321, first["preparedByPid"]); assertEquals("456", first["preparedProcessStartTicks"])
        assertEquals(38_640_614, saved.getLong("bytes")); assertEquals(321, saved.getInt("preparedByPid"))
        assertEquals("456", saved.getString("preparedProcessStartTicks"))
        assertEquals("2099276802a49982c7a7d050111020c0a278acb1def264046187a65aa84b05bc", saved.getString("sha256"))
        prepare(cache, identity(654, "789"))
        assertEquals(654, JSONObject(File(cache, "phase41c-memory-v2-metadata.json").readText()).getInt("preparedByPid"))
        assertEquals(originalSha, sha(artifact))
    }
}
