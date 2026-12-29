// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.engine

import com.lavacrafter.notes.sync.asset.AssetRef
import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.state.InMemorySyncStateStore
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Randomized runs: edits on every replica interleaved with the frames of running sessions,
 * connections dropped at random points, index rebuilds and lost sync state. After a final clean
 * session (or rounds of them, with three replicas) all replicas must hold the same content and
 * versions, and one more session must change nothing. Each seed is a reproducible case.
 */
class SyncConvergenceTest {
    @get:Rule
    val folder = TemporaryFolder()

    /** SYNC_RANDOM_SEEDS=<n> runs n times as many seeds, for a longer search. */
    private val seedFactor = System.getenv("SYNC_RANDOM_SEEDS")?.toIntOrNull() ?: 1

    private fun forSeeds(seeds: IntRange, body: (Int) -> Unit) {
        for (seed in seeds.first..seeds.last * seedFactor) {
            try {
                body(seed)
            } catch (e: AssertionError) {
                throw AssertionError("seed $seed: ${e.message}", e)
            }
        }
    }

    private val setKeys = (0 until 6).map { ObjectKey(SET_TYPE, "s$it") }
    private val opaqueKeys = (0 until 2).map { ObjectKey(OPAQUE_TYPE, "o$it") }

    private class Editor(private val random: Random, private val allowRemoval: Boolean) {
        private var counter = 0
        val added = HashMap<ObjectKey, MutableSet<String>>()

        fun edit(device: Device, setKeys: List<ObjectKey>, opaqueKeys: List<ObjectKey>) {
            if (allowRemoval && random.nextInt(10) == 0) {
                val key = opaqueKeys.random(random)
                device.put(key, "${device.id}-${counter++}".toByteArray())
                return
            }
            val key = setKeys.random(random)
            val roll = random.nextInt(100)
            when {
                allowRemoval && roll < 15 -> device.editLines(key) { lines ->
                    lines?.takeIf { it.isNotEmpty() }?.let { it - it.random(random) }
                }
                allowRemoval && roll < 22 -> if (device.lines(key) != null) device.put(key, null)
                else -> {
                    val token = "${device.id}-${counter++}"
                    added.getOrPut(key) { HashSet() } += token
                    device.editLines(key) { (it ?: emptySet()) + token }
                }
            }
        }
    }

    private fun devices(count: Int, clock: TestClock, seed: Int): List<Device> =
        (0 until count).map { i -> Device("dev-$i", instanceId = seed * 100L + i + 1, indexId = seed * 1000L + i, clock) }

    /** Runs a session with edits and disconnects mixed in; returns when it ends or is dropped. */
    private fun chaoticSession(x: Device, y: Device, random: Random, editor: Editor, config: SyncConfig) {
        val link = Link(x, y, random, config)
        while (true) {
            val roll = random.nextInt(100)
            when {
                roll < 8 -> {
                    val device = if (random.nextBoolean()) x else y
                    editor.edit(device, setKeys, opaqueKeys)
                    link.localChanged(device)
                }
                roll < 10 -> return // connection lost: frames in flight are gone
                !link.step() -> {
                    assertNull("no session fails: ${link.failure}", link.failure)
                    assertTrue("a session that has nothing in flight has finished", link.finished)
                    return
                }
            }
            assertNull(link.failure)
        }
    }

    private fun cleanSession(x: Device, y: Device, random: Random): Link = Link(x, y, random).also {
        it.runToEnd()
        assertNull(it.failure)
        assertTrue(it.finished)
    }

    private fun assertNothingLeft(x: Device, y: Device, random: Random) {
        val again = cleanSession(x, y, random)
        val stats = listOf(again.sessionA.stats, again.sessionB.stats)
        assertEquals("another session sends no entries", 0, stats.sumOf { it.recordsSent })
        assertEquals("another session merges nothing", 0, stats.sumOf { it.merges })
    }

    @Test
    fun twoReplicasConvergeUnderInterleavedEditsAndDisconnects() {
        forSeeds(1..40) { seed ->
            val random = Random(seed)
            val clock = TestClock()
            val (a, b) = devices(2, clock, seed)
            val editor = Editor(random, allowRemoval = true)
            val config = SyncConfig(maxRequestsInFlight = 1 + random.nextInt(4), maxRecordsPerUpdate = 1 + random.nextInt(5), chunkBytes = 16)
            repeat(30) { round ->
                repeat(random.nextInt(6)) { editor.edit(if (random.nextBoolean()) a else b, setKeys, opaqueKeys) }
                when (random.nextInt(30)) {
                    0 -> a.rebuildIndex(newIndexId = seed * 1000L + 500 + round)
                    1 -> b.replaceState(InMemorySyncStateStore(seed * 100L + 50 + round, seed * 1000L + 700 + round))
                }
                chaoticSession(a, b, random, editor, config)
            }
            cleanSession(a, b, random)
            assertConverged(a, b)
            assertNothingLeft(a, b, random)
        }
    }

    @Test
    fun noAddedLineIsLost() {
        forSeeds(1..30) { seed ->
            val random = Random(seed + 10_000)
            val clock = TestClock()
            val (a, b) = devices(2, clock, seed)
            val editor = Editor(random, allowRemoval = false)
            repeat(20) {
                repeat(random.nextInt(5)) { editor.edit(if (random.nextBoolean()) a else b, setKeys, opaqueKeys) }
                chaoticSession(a, b, random, editor, SyncConfig())
            }
            cleanSession(a, b, random)
            assertConverged(a, b)
            for ((key, tokens) in editor.added) assertEquals("seed $seed key $key", tokens, a.lines(key))
        }
    }

    @Test
    fun everyFileReferredToArrivesHoweverOftenTheConnectionBreaks() {
        forSeeds(1..30) { seed ->
            val random = Random(seed + 30_000)
            val (a, b) = devices(2, TestClock(), seed)
            for (device in listOf(a, b)) device.assets = FakeAssets(folder.newFolder("$seed-${device.id}"), device.repository)
            val editor = Editor(random, allowRemoval = true)
            val config = SyncConfig(assetChunkBytes = 100, assetChunksInFlight = 1 + random.nextInt(4))
            repeat(20) { round ->
                repeat(random.nextInt(3)) {
                    val device = if (random.nextBoolean()) a else b
                    val content = random.nextBytes(random.nextInt(1_500))
                    val name = if (random.nextInt(3) == 0) "old name $round-$it-${device.id}" else ContentHash.of(content).toHex()
                    val ref = AssetRef("note", "pdf/$name.pdf")
                    device.assets!!.put(ref, content)
                    device.editLines(setKeys.random(random)) { lines -> lines.orEmpty() + FakeAssets.referenceTo(ref) }
                }
                editor.edit(if (random.nextBoolean()) a else b, setKeys, opaqueKeys)
                chaoticSession(a, b, random, editor, config)
            }
            val last = cleanSession(a, b, random)
            assertConverged(a, b)
            assertEquals(emptySet<AssetRef>(), last.sessionA.missingAssets + last.sessionB.missingAssets)
            assertTrue(a.assets!!.referenced().isNotEmpty())
            for (ref in a.assets!!.referenced()) {
                assertArrayEquals("$ref", a.assets!!.fileOf(ref).readBytes(), b.assets!!.fileOf(ref).readBytes())
            }
            assertNothingLeft(a, b, random)
        }
    }

    @Test
    fun threeReplicasConvergeThroughPairwiseSessions() {
        forSeeds(1..20) { seed ->
            val random = Random(seed + 20_000)
            val clock = TestClock()
            val devices = devices(3, clock, seed)
            val editor = Editor(random, allowRemoval = true)
            repeat(40) {
                repeat(random.nextInt(4)) { editor.edit(devices.random(random), setKeys, opaqueKeys) }
                val pair = devices.shuffled(random).take(2)
                chaoticSession(pair[0], pair[1], random, editor, SyncConfig())
            }
            val pairs = listOf(0 to 1, 1 to 2, 2 to 0)
            var rounds = 0
            do {
                var changed = 0
                for ((i, j) in pairs) {
                    val link = cleanSession(devices[i], devices[j], random)
                    changed += link.sessionA.stats.recordsSent + link.sessionB.stats.recordsSent
                }
                rounds++
                assertTrue("seed $seed settles within 6 rounds", rounds <= 6)
            } while (changed > 0)
            assertConverged(*devices.toTypedArray())
        }
    }
}
