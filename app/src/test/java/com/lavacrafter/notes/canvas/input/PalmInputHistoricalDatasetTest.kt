// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.canvas.input

import android.view.InputDevice
import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PalmInputHistoricalDatasetTest {
    @Test
    fun historicalAllowAndBlockRangesOverlap() {
        val samples = loadSamples()
        val block = samples.filter { it.type == BLOCK }

        assertEquals(645, samples.size)
        assertEquals(192, samples.count { it.type == "ALLOW_SINGLE" })
        assertEquals(226, samples.count { it.type == "ALLOW_PINCH" })
        assertEquals(227, block.size)

        for (allowType in ALLOW_TYPES) {
            val allow = samples.filter { it.type == allowType }
            assertTrue("No samples for $allowType", allow.isNotEmpty())

            val allowContactRange = allow.rangeOf { it.contactMajor }
            val blockContactRange = block.rangeOf { it.contactMajor }
            val allowSizeRange = allow.rangeOf { it.size }
            val blockSizeRange = block.rangeOf { it.size }

            assertTrue(overlaps(allowContactRange, blockContactRange))
            assertTrue(overlaps(allowSizeRange, blockSizeRange))
            assertTrue(
                "A BLOCK sample must occur inside the $allowType contact/size range",
                block.any { sample ->
                    sample.contactMajor in allowContactRange && sample.size in allowSizeRange
                },
            )
        }
    }

    @Test
    fun noSimpleContactMajorOrSizeThresholdSeparatesBlockFromAllow() {
        val samples = loadSamples()
        val block = samples.filter { it.type == BLOCK }

        for (allowType in ALLOW_TYPES) {
            val allow = samples.filter { it.type == allowType }
            assertFalse(
                "$allowType must not be separable from BLOCK by one contactMajor threshold",
                canSeparateByOneSidedThreshold(
                    block.map { it.contactMajor },
                    allow.map { it.contactMajor },
                ),
            )
            assertFalse(
                "$allowType must not be separable from BLOCK by one size threshold",
                canSeparateByOneSidedThreshold(
                    block.map { it.size },
                    allow.map { it.size },
                ),
            )
        }
    }

    @Test
    fun currentDefaultPalmPolicyLeavesHistoricalAllowRowsAllowed() {
        val allow = loadSamples().filter { it.type in ALLOW_TYPES }

        allow.forEachIndexed { index, sample ->
            val event = sample.toFingerEvent()
            try {
                assertFalse(
                    "Default palm policy regressed ALLOW row ${index + 2}: $sample",
                    PalmInputPolicy.isPalmLike(
                        event = event,
                        pointerIndex = 0,
                        isSamsungSpenLike = { false },
                    ),
                )
            } finally {
                event.recycle()
            }
        }
    }

    private fun loadSamples(): List<HistoricalSample> {
        val stream = requireNotNull(javaClass.getResourceAsStream(DATASET_RESOURCE)) {
            "Missing test fixture $DATASET_RESOURCE"
        }
        return stream.bufferedReader().useLines { lines ->
            val rows = lines.toList()
            check(rows.isNotEmpty()) { "Empty test fixture $DATASET_RESOURCE" }
            check(rows.first().split(',') == HEADER) {
                "Unexpected header in $DATASET_RESOURCE: ${rows.first()}"
            }

            rows.drop(1).mapIndexed { index, line ->
                val columns = line.split(',')
                check(columns.size == HEADER.size) {
                    "Malformed row ${index + 2} in $DATASET_RESOURCE: $line"
                }
                HistoricalSample(
                    type = columns[0],
                    actual = columns[1],
                    label = columns[2],
                    touchMajor = columns[3].toFloat(),
                    toolMajor = columns[4].toFloat(),
                    contactMajor = columns[5].toFloat(),
                    size = columns[6].toFloat(),
                    pressure = columns[7].toFloat(),
                ).also { sample ->
                    check(sample.contactMajor == maxOf(sample.touchMajor, sample.toolMajor)) {
                        "contactMajor mismatch in fixture row ${index + 2}: $line"
                    }
                }
            }
        }
    }

    private fun canSeparateByOneSidedThreshold(block: List<Float>, allow: List<Float>): Boolean {
        val blockMin = block.minOrNull() ?: error("BLOCK values must not be empty")
        val blockMax = block.maxOrNull() ?: error("BLOCK values must not be empty")
        val allowMin = allow.minOrNull() ?: error("ALLOW values must not be empty")
        val allowMax = allow.maxOrNull() ?: error("ALLOW values must not be empty")

        // Covers both possible orientations: BLOCK >= threshold and BLOCK < threshold.
        return blockMin > allowMax || blockMax < allowMin
    }

    private fun overlaps(first: ClosedFloatingPointRange<Float>, second: ClosedFloatingPointRange<Float>): Boolean =
        first.start <= second.endInclusive && second.start <= first.endInclusive

    private fun List<HistoricalSample>.rangeOf(selector: (HistoricalSample) -> Float): ClosedFloatingPointRange<Float> {
        return minOf(selector).rangeTo(maxOf(selector))
    }

    private fun HistoricalSample.toFingerEvent(): MotionEvent {
        val properties = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            },
        )
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                pressure = pressure
                size = size
                touchMajor = touchMajor
                toolMajor = toolMajor
            },
        )
        return MotionEvent.obtain(
            0L,
            0L,
            MotionEvent.ACTION_DOWN,
            1,
            properties,
            coords,
            0,
            0,
            1f,
            1f,
            0,
            0,
            InputDevice.SOURCE_TOUCHSCREEN,
            0,
        )
    }

    private data class HistoricalSample(
        val type: String,
        val actual: String,
        val label: String,
        val touchMajor: Float,
        val toolMajor: Float,
        val contactMajor: Float,
        val size: Float,
        val pressure: Float,
    )

    private companion object {
        const val DATASET_RESOURCE = "/issue74/initial-sampling/samples.csv"
        const val BLOCK = "BLOCK"
        val ALLOW_TYPES = listOf("ALLOW_SINGLE", "ALLOW_PINCH")
        val HEADER = listOf(
            "type",
            "actual",
            "label",
            "touchMajor",
            "toolMajor",
            "contactMajor",
            "size",
            "pressure",
        )
    }
}
