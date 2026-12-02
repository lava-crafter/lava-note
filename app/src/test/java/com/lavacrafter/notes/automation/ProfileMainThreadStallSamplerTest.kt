// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.automation

import org.junit.Assert.assertEquals
import org.junit.Test

class ProfileMainThreadStallSamplerTest {
    private var stack = listOf("a.B.c(B.kt:1)")
    private val ms = 1_000_000L

    @Test
    fun onlyLateHeartbeatsAreSampledAndIdenticalRunsMerge() {
        val sampler = ProfileMainThreadStallSampler(clock = { 0L }, stack = { stack })
        sampler.setLastBeatForTest(0L)
        sampler.observe(50 * ms)
        assertEquals(0, samples(sampler).size)
        sampler.observe(120 * ms)
        sampler.observe(140 * ms)
        stack = listOf("x.Y.z(Y.kt:2)")
        sampler.observe(160 * ms)
        sampler.setLastBeatForTest(500 * ms)
        sampler.observe(700 * ms)
        val samples = samples(sampler)
        assertEquals(listOf(2, 1, 1), samples.map { it["count"] })
        assertEquals(listOf(120 * ms, 140 * ms), listOf(samples[0]["firstAtNanos"], samples[0]["lastAtNanos"]))
        assertEquals(listOf(140L, 160L, 200L), samples.map { it["lateMs"] })
        assertEquals(listOf("x.Y.z(Y.kt:2)"), samples[2]["stack"])
    }

    @Test
    fun samplesAreBounded() {
        val sampler = ProfileMainThreadStallSampler(clock = { 0L }, stack = { stack })
        sampler.setLastBeatForTest(0L)
        repeat(ProfileMainThreadStallSampler.MAX_SAMPLES + 3) { index ->
            stack = listOf("f$index")
            sampler.observe((200L + index) * ms)
        }
        val snapshot = sampler.snapshot()
        assertEquals(ProfileMainThreadStallSampler.MAX_SAMPLES, (snapshot["samples"] as List<*>).size)
        assertEquals(3L, snapshot["droppedSamples"])
    }

    @Suppress("UNCHECKED_CAST")
    private fun samples(sampler: ProfileMainThreadStallSampler) =
        sampler.snapshot()["samples"] as List<Map<String, Any?>>
}
