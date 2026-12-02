// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProfilePreparedNativeModelInputTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun cache(): File = File(temporary.root, "com.lavacrafter.notes.profile/cache").apply { mkdirs() }
    private fun fixture(id: String = "input1", files: Map<String, String> = mapOf(
        "branches.bin" to "1:${"a".repeat(64)}",
        "branches/main/manifest.bin" to "2:${"b".repeat(64)}",
        "pdf/test.pdf" to "38640614:${ProfilePreparedNativeModelInput.FIXTURE_SHA}",
    )) = ProfilePreparedNativeModelInput(id, 1, 2, 1, 1, "a".repeat(64), "b".repeat(64),
        100, "1000", 90, "900", "boot", "fp", files)

    private fun metadata(cache: File, id: String = "input1") = File(cache, "phase6-native-model-input-v2-$id.json")
    private fun rejected(block: () -> Unit) { assertTrue(runCatching(block).isFailure) }

    @Test fun publishAndLoadPreservesPreparedFactsAndArtifactDigest() {
        val dir = cache(); val input = fixture()
        input.publish(dir)
        val artifact = ProfilePreparedNativeModelInput.artifactSha256(dir, input.id)
        val loaded = ProfilePreparedNativeModelInput.load(dir, input.id, 200, "boot", "fp")
        assertEquals(input, loaded)
        assertEquals(input.inputFacts(), loaded.inputFacts())
        assertEquals(artifact, ProfilePreparedNativeModelInput.artifactSha256(dir, input.id))
        assertFalse(metadata(dir).readText().contains("template"))
        rejected { input.publish(dir) }
    }

    @Test fun rejectsInvalidIdentityCachePidBootAndFingerprint() {
        rejected { fixture("../escape") }
        rejected { fixture(files = mapOf("branches.bin" to "1:${"a".repeat(64)}", "pdf/test.pdf" to "1:${"b".repeat(64)}")) }
        val dir = cache(); fixture().publish(dir)
        listOf(100, 90).forEach { pid -> rejected { ProfilePreparedNativeModelInput.load(dir, "input1", pid, "boot", "fp") } }
        rejected { ProfilePreparedNativeModelInput.load(dir, "input1", 200, "other", "fp") }
        rejected { ProfilePreparedNativeModelInput.load(dir, "input1", 200, "boot", "other") }
        rejected { ProfilePreparedNativeModelInput.artifactSha256(File(temporary.root, "elsewhere").apply { mkdirs() }, "input1") }
        File(dir, "phase6-native-model-input-v2-input1.json.tmp").writeText("partial")
        rejected { fixture().publish(dir) }
    }

    @Test fun rejectsMutatedMetadataFactsAndSnapshots() {
        val dir = cache(); fixture().publish(dir); val file = metadata(dir)
        val original = JSONObject(file.readText())
        val mutations: List<(JSONObject) -> Unit> = listOf(
            { it.put("diagnosticOnly", "true") }, { it.put("notePreparedByPid", "100") },
            { it.put("notePreparedByPid", true) }, { it.put("notePreparedStartTicks", 1000) },
            { it.put("noteFilesSha256", "0".repeat(64)) }, { it.put("noteFileCount", 99) },
            { it.put("dataOnlyPrimingReads", 1) }, { it.put("contract", "phase6-native-model-input-v1") },
            { it.getJSONObject("noteFiles").remove("branches/main/manifest.bin") },
            { it.getJSONObject("noteFiles").put("../escape", "1:${"a".repeat(64)}") },
        )
        mutations.forEach { mutate ->
            file.writeText(JSONObject(original.toString()).also(mutate).toString())
            rejected { ProfilePreparedNativeModelInput.load(dir, "input1", 200, "boot", "fp") }
        }
    }

    @Test fun partialOrSymlinkedStagingCannotPublishOrTouchItsTarget() {
        val dir = cache()
        val staging = File(dir, metadata(dir).name + ".tmp")
        staging.writeText("previous partial")
        rejected { fixture().publish(dir) }
        assertFalse(metadata(dir).exists())
        assertEquals("previous partial", staging.readText())
        staging.delete()
        val outside = File(temporary.root, "outside.txt").apply { writeText("preserve me") }
        java.nio.file.Files.createSymbolicLink(staging.toPath(), outside.toPath())
        rejected { fixture().publish(dir) }
        assertEquals("preserve me", outside.readText())
    }

    @Test fun oneCountedSetupProcessCanVerifyPdfAndPrepareNote() {
        val dir = cache()
        val input = fixture().copy(pdfPreparedPid = 100, pdfPreparedStartTicks = "1000")
        input.publish(dir)
        assertEquals(input, ProfilePreparedNativeModelInput.load(dir, "input1", 200, "boot", "fp"))
        rejected { input.copy(pdfPreparedStartTicks = "999") }
    }

    @Test fun rejectsInvalidTicksAndIdsAndUnsafeMetadataFiles() {
        listOf("0", "-1", "x").forEach { ticks -> rejected { fixture().copy(preparedStartTicks = ticks) } }
        rejected { fixture().copy(noteId = 0) }
        val dir = cache()
        rejected { ProfilePreparedNativeModelInput.load(dir, "input1", 200, "boot", "fp") }
        val link = metadata(dir)
        val outside = File(temporary.root, "outside.json").apply { writeText("{}") }
        try {
            java.nio.file.Files.createSymbolicLink(link.toPath(), outside.toPath())
            rejected { ProfilePreparedNativeModelInput.load(dir, "input1", 200, "boot", "fp") }
        } catch (_: UnsupportedOperationException) { /* symlinks unavailable on this host */ }
    }
}
