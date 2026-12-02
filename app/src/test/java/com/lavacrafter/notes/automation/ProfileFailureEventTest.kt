// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProfileFailureEventTest {
    @Test fun largeEscapedFailureStillHasAParseableBoundedControlMarker() {
        val error = "\"\\\n\u0001".repeat(4_000)
        val payload = JSONObject(profileFailureEventValues(error))
            .put("event", "profile-canvas-performance-failed").toString()
        assertTrue(payload.toByteArray(Charsets.UTF_8).size < 3_000)
        val parsed = JSONObject(payload)
        assertEquals("profile-canvas-performance-failed", parsed.getString("event"))
        assertEquals(error.take(256), parsed.getString("error"))
        assertEquals(error.length, parsed.getInt("errorCharacters"))
        assertTrue(parsed.getBoolean("errorTruncated"))
    }

    @Test fun ordinaryFailureIsNotChangedOrReportedAsTruncated() {
        val error = "memory stage did not complete its real production action/current frame"
        val values = profileFailureEventValues(error)
        assertEquals(error, values["error"])
        assertEquals(false, values["errorTruncated"])
    }
}
