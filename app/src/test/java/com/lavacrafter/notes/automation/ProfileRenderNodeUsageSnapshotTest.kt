// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProfileRenderNodeUsageSnapshotTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Before fun resetInitialization() {
        val field = ProfileRenderNodeUsageSnapshot::class.java.getDeclaredField("initializedCachePath")
        field.isAccessible = true
        field.set(ProfileRenderNodeUsageSnapshot, null)
    }

    private fun profileCache(): java.io.File = temporaryFolder.newFolder("com.lavacrafter.notes.profile", "cache")

    @Test fun rejectsNonProfileCachePath() {
        val invalid = temporaryFolder.newFolder("not-the-profile", "cache")
        try {
            ProfileRenderNodeUsageSnapshot.initialize(invalid)
            throw AssertionError("Expected invalid cache path to be rejected")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun rejectsMoreThan2048NodesWithoutWritingOutput() {
        val cache = profileCache()
        ProfileRenderNodeUsageSnapshot.initialize(cache)
        try {
            ProfileRenderNodeUsageSnapshot.capture(arrayOfNulls<Any?>(2049))
            throw AssertionError("Expected oversized input to be rejected")
        } catch (_: IllegalArgumentException) { }
        assertFalse(java.io.File(cache, "phase6-rendernode-usage.json").exists())
    }

    @Test fun captureRequiresInitialization() {
        try {
            ProfileRenderNodeUsageSnapshot.capture(emptyArray())
            throw AssertionError("Expected uninitialized capture to be rejected")
        } catch (_: IllegalStateException) { }
    }

    @Test fun prefixCaptureDoesNotCountObserverArrayPadding() {
        val cache = profileCache()
        ProfileRenderNodeUsageSnapshot.initialize(cache)
        ProfileRenderNodeUsageSnapshot.capturePrefix(arrayOfNulls<Any?>(2048), 0)
        val result = JSONObject(java.io.File(cache, "phase6-rendernode-usage.json").readText())
        assertEquals(0, result.getInt("nodeCount"))
        assertTrue(result.getBoolean("valid"))
        for (count in listOf(-1, 2049)) {
            try {
                ProfileRenderNodeUsageSnapshot.capturePrefix(arrayOfNulls<Any?>(2048), count)
                throw AssertionError("Invalid prefix must be rejected")
            } catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun invalidEntriesKeepUnknownUsageNullAndInvalidateSum() {
        val cache = profileCache()
        ProfileRenderNodeUsageSnapshot.initialize(cache)
        ProfileRenderNodeUsageSnapshot.capture(arrayOf(null, Any()))
        val result = JSONObject(java.io.File(cache, "phase6-rendernode-usage.json").readText())
        assertFalse(result.getBoolean("valid"))
        assertTrue(result.isNull("sumUsageBytes"))
        val entries = result.getJSONArray("perNode")
        assertTrue(entries.getJSONObject(0).isNull("usageBytes"))
        assertTrue(entries.getJSONObject(1).isNull("usageBytes"))
        assertEquals(2, result.getInt("nodeCount"))
    }

    @Test fun emptySnapshotReportsDiagnosticScopeAndCanReplaceOutput() {
        val cache = profileCache()
        ProfileRenderNodeUsageSnapshot.initialize(cache)
        val output = java.io.File(cache, "phase6-rendernode-usage.json")
        ProfileRenderNodeUsageSnapshot.capture(emptyArray())
        val firstText = output.readText()
        val first = JSONObject(firstText)
        assertEquals(0, first.getInt("nodeCount"))
        assertTrue(first.getBoolean("diagnosticOnly"))
        assertFalse(first.getBoolean("acceptanceEligible"))
        assertTrue(first.getString("scope").contains("excludes children, bitmaps"))
        assertTrue(first.getJSONArray("perNode").length() == 0)

        ProfileRenderNodeUsageSnapshot.capture(arrayOf(null))
        val second = JSONObject(output.readText())
        assertEquals(1, second.getInt("nodeCount"))
        assertTrue(output.readText() != firstText)
    }
}
