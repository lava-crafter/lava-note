// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.model

/** How two versions of one object relate. */
enum class Ordering { EQUAL, BEFORE, AFTER, CONCURRENT }

/**
 * A version vector: for each replica instance that changed the object, how many changes of that
 * instance this version includes. Instances are random 64-bit IDs, regenerated whenever a device's
 * data may have gone back in time, so a counter is never reused for different content.
 * Missing entries count as zero; counters are always positive.
 */
class VersionVector private constructor(private val counters: Map<Long, Long>) {

    val isEmpty: Boolean get() = counters.isEmpty()

    /** The entries sorted by instance ID, which is also how they go on the wire. */
    val entries: List<Pair<Long, Long>> get() = counters.entries.sortedBy { it.key }.map { it.key to it.value }

    operator fun get(instance: Long): Long = counters[instance] ?: 0L

    /** This version plus one more change by [instance]. */
    fun increment(instance: Long): VersionVector = VersionVector(counters + (instance to get(instance) + 1))

    /** The smallest version that includes both this one and [other]. */
    fun merge(other: VersionVector): VersionVector {
        val result = HashMap(counters)
        other.counters.forEach { (instance, value) -> result.merge(instance, value, ::maxOf) }
        return VersionVector(result)
    }

    fun compare(other: VersionVector): Ordering {
        var less = false
        var greater = false
        for (instance in counters.keys + other.counters.keys) {
            val mine = get(instance)
            val theirs = other[instance]
            if (mine < theirs) less = true
            if (mine > theirs) greater = true
        }
        return when {
            less && greater -> Ordering.CONCURRENT
            less -> Ordering.BEFORE
            greater -> Ordering.AFTER
            else -> Ordering.EQUAL
        }
    }

    /** True when this version includes every change in [other]. */
    fun dominates(other: VersionVector): Boolean = compare(other).let { it == Ordering.AFTER || it == Ordering.EQUAL }

    override fun equals(other: Any?): Boolean = other is VersionVector && counters == other.counters

    override fun hashCode(): Int = counters.hashCode()

    override fun toString(): String =
        entries.joinToString(prefix = "{", postfix = "}") { (instance, value) -> "%x:%d".format(instance, value) }

    companion object {
        val EMPTY = VersionVector(emptyMap())

        fun of(vararg entries: Pair<Long, Long>): VersionVector = of(entries.asList())

        fun of(entries: Collection<Pair<Long, Long>>): VersionVector {
            val map = HashMap<Long, Long>()
            for ((instance, value) in entries) {
                require(value > 0) { "version counters must be positive, was $value" }
                require(map.put(instance, value) == null) { "instance %x appears twice".format(instance) }
            }
            return VersionVector(map)
        }
    }
}
