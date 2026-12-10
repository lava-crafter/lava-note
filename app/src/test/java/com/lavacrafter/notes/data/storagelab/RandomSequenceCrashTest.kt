// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.storagelab

import android.content.Context
import com.lavacrafter.notes.data.storagelab.KnownStorageIssues.expectOnly
import java.util.UUID
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Random operation sequences, each replayed against the in-memory [ModelState] with no crash and
 * then with randomly chosen crash points. Seeds are fixed so a failure names its seed and can be
 * replayed; set STORAGE_RANDOM_SEEDS (and STORAGE_RANDOM_SAMPLES) to soak with more.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RandomSequenceCrashTest {
    private val seeds = System.getenv("STORAGE_RANDOM_SEEDS")?.toIntOrNull() ?: 8
    private val samples = System.getenv("STORAGE_RANDOM_SAMPLES")?.toIntOrNull() ?: 20

    /** Builds a valid op list by simulating the model with placeholder page ids. */
    private fun generate(random: Random, length: Int): Script {
        var state = ModelState(listOf(1L), emptyMap())
        var fakePageId = 1000L
        var nextStroke = 1
        var fakeImageId = 0L
        var nextMath = 1
        val ops = mutableListOf<Op>()
        repeat(length) {
            val op: Op = when (random.nextInt(19)) {
                0, 1, 2, 3 -> AddStrokes(random.nextInt(state.pages.size), (0 until random.nextInt(1, 5)).map { nextStroke++ })
                4 -> if (state.strokes.isEmpty()) AddStrokes(0, listOf(nextStroke++)) else RemoveStrokes(state.strokes.keys.shuffled(random).take(random.nextInt(1, 4)))
                5 -> if (state.strokes.isEmpty()) AddStrokes(0, listOf(nextStroke++)) else {
                    val old = state.strokes.entries.first().let { first -> state.strokes.filterValues { it == first.value }.keys.sorted().take(2) }
                    ReplaceStrokes(old, old.map { nextStroke++ })
                }
                6 -> AddPage(if (random.nextBoolean()) null else random.nextInt(state.pages.size + 1))
                7 -> MovePage(random.nextInt(state.pages.size), random.nextInt(state.pages.size))
                8 -> if (state.pages.size > 1) DeletePage(random.nextInt(state.pages.size)) else AddPage(null)
                9 -> if (random.nextBoolean()) CopyPage(random.nextInt(state.pages.size)) else Compact
                10 -> ImportImage(random.nextInt(state.pages.size), unreadable = random.nextInt(4) == 0)
                11 -> SaveMath(
                    random.nextInt(state.pages.size),
                    (0 until random.nextInt(0, 3)).map { "m${nextMath++}" },
                    full = random.nextBoolean(),
                )
                12 -> ImportPdf(
                    if (random.nextBoolean()) null else random.nextInt(state.pages.size + 1),
                    pageCount = random.nextInt(1, 4),
                    unreadable = random.nextInt(4) == 0,
                )
                13 -> if (random.nextBoolean()) {
                    ReplacePageWithPdf(random.nextInt(state.pages.size), pageCount = 2)
                } else {
                    ReplacePageWithPdf(random.nextInt(state.pages.size), pageCount = 3, selection = listOf(2, 0))
                }
                14 -> ImportPdf(
                    if (random.nextBoolean()) null else random.nextInt(state.pages.size + 1),
                    pageCount = 3,
                    selection = listOf(random.nextInt(3)),
                )
                16 -> SaveImages(random.nextInt(state.pages.size))
                17 -> DeleteMathWorkspace
                15 -> SavePageList(reversed = random.nextBoolean(), dropIndex = if (random.nextBoolean()) random.nextInt(state.pages.size) else null)
                else -> if (random.nextBoolean()) Compact else AddStrokes(random.nextInt(state.pages.size), listOf(nextStroke++), global = true)
            }
            val result = when (op) {
                is AddPage, is CopyPage -> OpResult(++fakePageId)
                is ImportImage -> if (op.unreadable) OpResult() else OpResult(imageId = ++fakeImageId)
                is ImportPdf -> if (op.unreadable) OpResult() else OpResult(addedPageIds = List(op.importedPageCount) { ++fakePageId })
                // A guess (the page may not be replaceable); later ops only use it to pick page indexes.
                is ReplacePageWithPdf -> OpResult(addedPageIds = List(op.importedPageCount) { ++fakePageId })
                else -> OpResult()
            }
            state = op.expected(state, result)
            nextStroke = maxOf(nextStroke, state.maxStrokeId() + 1)
            ops += op
        }
        return Script("random", ops = ops)
    }

    @Test
    fun randomSequencesAgreeWithTheModelAndSurviveRandomCrashes() {
        val context: Context = RuntimeEnvironment.getApplication()
        val issues = linkedMapOf<String, MutableList<String>>()
        var crashPoints = 0
        for (seed in 1..seeds) {
            val random = Random(seed)
            val script = generate(random, length = 10)
            val lab = StorageLab(context, UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
            try {
                // Roughly one crash point in `rate` is exercised; the draw depends only on the seed.
                val rate = (1200 / samples).coerceAtLeast(2)
                val result = CrashMatrix(lab).run(Script("random-seed-$seed", ops = script.ops)) { _, _ -> random.nextInt(rate) == 0 }
                assertEquals("seed $seed: model disagrees without any crash: ${script.ops.map { it.label }}", emptyList<String>(), result.baselineProblems)
                crashPoints += result.crashPoints
                result.divergences.forEach { issues.getOrPut(it.issue) { mutableListOf() } += "seed=$seed $it" }
            } finally {
                lab.close()
            }
        }
        println("RANDOM seeds=$seeds crashPoints=$crashPoints divergences=" + issues.mapValues { it.value.size })
        expectOnly(issues, "random sequences")
    }
}
