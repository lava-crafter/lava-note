// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.Properties
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Checks the runner for two devices, not the app:
 *
 *   ./gradlew deviceAcceptance -Psuite=pair-selftest -Pserial=<a> -PpeerSerial=<b>
 *
 * Each device gets its own role, both run at the same time ([roleA] and [roleB] take long enough for
 * the runner to see it), and app data stays while [secondPhase] runs in a new process.
 */
class PairSelfTest {
    private val arguments get() = InstrumentationRegistry.getArguments()
    private val role get() = arguments.getString("pairRole")
    private val runId get() = arguments.getString("runId")

    /** In the directory that the runner brings back. */
    private val fixture
        get() = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "test-artifacts/pair-self-test.properties")

    @Before fun onlyOnTwoDevices() = assumeTrue(role != null)

    @Test fun roleA() = firstPhase("a")

    @Test fun roleB() = firstPhase("b")

    private fun firstPhase(expected: String) {
        assertEquals(expected, role)
        assertTrue("app data was cleared before the run", !fixture.exists())
        fixture.parentFile!!.mkdirs()
        val properties = Properties().apply {
            setProperty("role", expected)
            setProperty("runId", runId!!)
            setProperty("pid", Process.myPid().toString())
        }
        fixture.outputStream().use { properties.store(it, null) }
        Thread.sleep(OVERLAP_MILLIS)
    }

    @Test fun secondPhase() {
        val properties = Properties().apply { fixture.inputStream().use { load(it) } }
        assertEquals(properties.getProperty("role"), role)
        assertEquals(properties.getProperty("runId"), runId)
        assertNotEquals("a new process", properties.getProperty("pid"), Process.myPid().toString())
    }

    private companion object {
        const val OVERLAP_MILLIS = 20_000L
    }
}
