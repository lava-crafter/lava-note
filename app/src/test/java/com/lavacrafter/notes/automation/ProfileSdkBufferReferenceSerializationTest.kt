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
}
