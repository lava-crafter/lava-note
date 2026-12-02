// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.pluginpoc

import com.lavacrafter.plugin.math.CurveBatch
import com.lavacrafter.notes.math.MathComputedGeometry
import com.lavacrafter.notes.math.MathCurvePoint
import kotlin.math.ceil
import kotlin.math.floor

data class PocCurveKey(val revision: Long, val inputHash: String, val engine: String,
    val minX: Double, val maxX: Double, val minY: Double, val maxY: Double, val count: Int) {
    fun matches(batch: CurveBatch): Boolean = revision == batch.revision && inputHash == batch.inputHash &&
        engine == batch.engine && minX == batch.minX && maxX == batch.maxX &&
        minY == batch.minY && maxY == batch.maxY && count == batch.points.size

    companion object {
        fun create(revision: Long, expression: String, engine: String, minX: Double, maxX: Double,
            minY: Double, maxY: Double, pixelWidth: Int): PocCurveKey {
            val count = when { pixelWidth <= 512 -> 201; pixelWidth <= 1024 -> 401; else -> 801 }
            return PocCurveKey(revision, CurveBatch.hashExpression(expression), engine,
                floor(minX * 4) / 4, ceil(maxX * 4) / 4, floor(minY * 4) / 4, ceil(maxY * 4) / 4, count)
        }
    }
}

data class PocCurveResult(val key: PocCurveKey, val batch: CurveBatch) {
    val geometry = MathComputedGeometry(batch.points.map { MathCurvePoint(it.x, it.y, it.connected) })
    val estimatedBytes: Int get() = batch.points.size * 96 + 1024
}

data class PocCurveTicket(val sessionId: String, val generation: Long, val key: PocCurveKey)

class PocCurvePublication {
    @Volatile var ticket: PocCurveTicket? = null
        private set
    fun select(value: PocCurveTicket?) { ticket = value }
    fun accepts(value: PocCurveTicket, batch: CurveBatch, revision: Long): Boolean =
        value == ticket && revision == value.key.revision && value.key.matches(batch)
}

class PocCurveCache(private val maxEntries: Int = 8, private val maxBytes: Int = 1024 * 1024) {
    private val entries = LinkedHashMap<PocCurveKey, PocCurveResult>(8, .75f, true)
    @get:Synchronized val size: Int get() = entries.size
    @get:Synchronized val bytes: Int get() = entries.values.sumOf { it.estimatedBytes }
    @Synchronized operator fun get(key: PocCurveKey): PocCurveResult? = entries[key]
    @Synchronized fun put(result: PocCurveResult) {
        if (result.estimatedBytes > maxBytes) return
        entries[result.key] = result
        while (entries.size > maxEntries || bytes > maxBytes) entries.remove(entries.keys.first())
    }
}
