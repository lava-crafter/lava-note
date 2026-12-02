// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProfileSdkBufferReferenceSerializationTest {
    @Test fun artGcSnapshotRoundTripsThroughRealAndroidJsonIncludingUnsupported() {
        val supported = ProfileArtGcProgressProbe.capture(true, true, { 100L }, { "5" }, {
            mapOf("art.gc.gc-count" to "5", "art.gc.bytes-freed" to "1024", "other" to "omitted")
        })!!
        val parsed = JSONObject(JSONObject(supported).toString())
        assertEquals(5L, parsed.getLong("gcCount"))
        assertEquals("1024", parsed.getJSONObject("runtimeStats").getString("art.gc.bytes-freed"))
        assertEquals(false, parsed.getJSONObject("runtimeStats").has("other"))
        assertEquals(true, parsed.isNull("readError"))
        val unavailable = ProfileArtGcProgressProbe.capture(true, false, { 1L }, { null }, { emptyMap() })!!
        assertEquals(true, JSONObject(JSONObject(unavailable).toString()).isNull("gcCount"))
    }

    @Test fun nestedDiagnosticRoundTripsThroughAndroidJsonWithoutNonStringKeys() {
        val probe = ProfileSdkBufferReferenceProbe()
        val buffer = Any()
        val mesh = Any()
        probe.recordPairs(-2, mapOf(buffer to mesh).entries)
        val raw = JSONObject(mapOf("lifecycleReferences" to mapOf("sdkBufferReferences" to probe.snapshot()))).toString()
        val diagnostic = JSONObject(raw).getJSONObject("lifecycleReferences").getJSONObject("sdkBufferReferences")
        assertEquals(-2, diagnostic.getJSONArray("sampleWindowCycles").getInt(0))
        val cycle = diagnostic.getJSONObject("byCycle").getJSONObject("-2")
        assertEquals(1, cycle.getInt("sampledPairs"))
        assertEquals(1, cycle.getInt("bothAlive"))
    }

    @Test fun naturalRootFrameNullableAndCommittedRecordsRoundTripThroughAndroidJson() {
        val probe = ProfileClosedFrameProbe()
        probe.beginClose(-2, 10)
        val empty = JSONObject(mapOf("naturalClosedFrameDiagnostic" to probe.snapshot())).toString()
        val row = JSONObject(empty).getJSONObject("naturalClosedFrameDiagnostic").getJSONArray("history").getJSONObject(0)
        assertEquals(-2, row.getInt("cycle"))
        assertEquals(true, row.isNull("committedAtNanos"))
        val ticket = requireNotNull(probe.onRootDraw(11, 0, 0, true))
        probe.endClose(-2)
        probe.onCommit(ticket, 12)
        val final = JSONObject(mapOf("naturalClosedFrameDiagnosticFinal" to probe.snapshot())).toString()
        val committed = JSONObject(final).getJSONObject("naturalClosedFrameDiagnosticFinal").getJSONArray("history").getJSONObject(0)
        assertEquals(12L, committed.getLong("committedAtNanos"))
        assertEquals(0, committed.getInt("ownerCount"))
    }

    @Test fun sdkNativePointerAggregatesRoundTripWithoutAddressesOrNonStringKeys() {
        val probe = ProfileSdkNativePointerProbe(sampleStride = 1)
        probe.enter(-2, "scale10")
        probe.labelSample(probe.onAlloc(123), "sdk.Mesh")
        probe.enter(1, "closed")
        probe.onCleanup(123)
        val text = JSONObject(mapOf("sdkNativePointerReferences" to probe.snapshot())).toString()
        val result = JSONObject(text).getJSONObject("sdkNativePointerReferences")
        assertEquals(1L, result.getLong("allocCallbacks"))
        assertEquals(1L, result.getLong("cleanupCallbacks"))
        assertEquals(1L, result.getJSONObject("byCycle").getJSONObject("-2").getLong("matchedSampleCleanups"))
        assertEquals(0, result.getJSONObject("types").getJSONObject("sdk.Mesh").getInt("liveSamples"))
        assertEquals(false, text.contains("\"pointer\""))
        assertEquals(true, result.getBoolean("pairingEvidenceComplete"))
    }
}
