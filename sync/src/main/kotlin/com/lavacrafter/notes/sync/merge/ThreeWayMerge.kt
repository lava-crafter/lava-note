// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.merge

// Generic three-way merges. Each takes the common ancestor (base), the two sides, and for the
// cases a merge cannot settle, preferLocal: which side wins. Callers derive preferLocal from a
// rule both replicas evaluate the same way (TieBreak), so that
//   merge(base, a, b, p) == merge(base, b, a, !p)   (swapping the sides gives the same result),
//   merge(base, x, x, p) == x                         (merging again changes nothing),
//   merge(base, x, base, p) == merge(base, base, x, p) == x   (one-sided changes are taken as they are).

/** A merged value and the values that lost a conflict on the way. */
data class Merged<T>(val value: T, val conflicts: List<Conflict<*>> = emptyList())

/** Both sides changed [field] differently; [kept] went into the result, [lost] did not. */
data class Conflict<V>(val field: String, val kept: V, val lost: V)

/** A merged value; [conflict] is set when both sides changed it differently. */
data class ValueMerge<T>(val value: T, val conflict: Conflict<T>?)

/** Merges one value. A conflict is reported under the name [field]. */
fun <T> mergeValue(base: T, local: T, remote: T, preferLocal: Boolean, field: String = ""): ValueMerge<T> = when {
    local == remote -> ValueMerge(local, null)
    local == base -> ValueMerge(remote, null)
    remote == base -> ValueMerge(local, null)
    else -> conflict(local, remote, preferLocal, field)
}

/** [mergeValue] when there is no common ancestor: any difference is a conflict. */
fun <T> mergeValueWithoutBase(local: T, remote: T, preferLocal: Boolean, field: String = ""): ValueMerge<T> =
    if (local == remote) ValueMerge(local, null) else conflict(local, remote, preferLocal, field)

private fun <T> conflict(local: T, remote: T, preferLocal: Boolean, field: String): ValueMerge<T> =
    if (preferLocal) ValueMerge(local, Conflict(field, local, remote)) else ValueMerge(remote, Conflict(field, remote, local))

/**
 * Merges sets: an element is in the result unless one side removed it from [base], and an element
 * either side added is in the result. Without a common ancestor pass an empty base (union).
 */
fun <T> mergeSet(base: Set<T>, local: Set<T>, remote: Set<T>): Set<T> {
    val result = LinkedHashSet<T>()
    for (element in local) if (element in remote || element !in base) result += element
    for (element in remote) if (element !in base) result += element
    return result
}

/**
 * Merges maps key by key. A key added on one side is added. A key removed on one side is removed
 * if the other side left its value unchanged, and kept with the other side's value if it was
 * changed there (an edit beats a removal). A key present on both sides gets [mergeEntry], whose
 * base is null when the key was not in [base].
 */
fun <K, V : Any> mergeMap(
    base: Map<K, V>,
    local: Map<K, V>,
    remote: Map<K, V>,
    mergeEntry: (key: K, base: V?, local: V, remote: V) -> V,
): Map<K, V> {
    val result = LinkedHashMap<K, V>()
    for (key in local.keys + remote.keys) {
        val b = base[key]
        val l = local[key]
        val r = remote[key]
        val value = when {
            l != null && r != null -> mergeEntry(key, b, l, r)
            l != null -> if (b == null || l != b) l else null
            r != null -> if (b == null || r != b) r else null
            else -> null
        }
        if (value != null) result[key] = value
    }
    return result
}

/**
 * Merges ordered lists of distinct elements. Membership follows [mergeSet]. The order comes from
 * one side, the primary: the side that reordered the elements it shares with [base] if only one
 * did, otherwise the preferred side. Elements only the other side has are then placed right
 * after the element that precedes them on that side (at the front if none does), keeping their
 * order there.
 */
fun <T> mergeOrderedList(base: List<T>, local: List<T>, remote: List<T>, preferLocal: Boolean): List<T> {
    require(local.toSet().size == local.size && remote.toSet().size == remote.size && base.toSet().size == base.size) {
        "ordered lists must not contain an element twice"
    }
    val members = mergeSet(base.toSet(), local.toSet(), remote.toSet())
    val localReordered = reordered(base, local)
    val remoteReordered = reordered(base, remote)
    val primaryIsLocal = when {
        localReordered != remoteReordered -> localReordered
        else -> preferLocal
    }
    val primary = if (primaryIsLocal) local else remote
    val secondary = if (primaryIsLocal) remote else local
    val primarySet = primary.toHashSet()
    // Every element only the secondary side has, under the element of the primary side it comes after.
    val atFront = ArrayList<T>()
    val after = HashMap<T, MutableList<T>>()
    var run: MutableList<T> = atFront
    for (element in secondary) {
        if (element !in members) continue
        if (element in primarySet) run = after.getOrPut(element) { ArrayList() } else run += element
    }
    val result = ArrayList<T>(members.size)
    result += atFront
    for (element in primary) {
        if (element !in members) continue
        result += element
        after[element]?.let { result += it }
    }
    return result
}

/** True when [side] orders the elements it shares with [base] differently from [base]. */
private fun <T> reordered(base: List<T>, side: List<T>): Boolean {
    val sideSet = side.toHashSet()
    val baseSet = base.toHashSet()
    return base.filter { it in sideSet } != side.filter { it in baseSet }
}

/**
 * Merges records field by field with [mergeValue]. Fields not listed are taken from the preferred
 * side, so list every field that can change. Each conflict names its field.
 */
class RecordMerge<T>(private val fields: List<Field<T, *>>) {

    class Field<T, V>(val name: String, val get: (T) -> V, val set: (T, V) -> T)

    fun merge(base: T?, local: T, remote: T, preferLocal: Boolean): Merged<T> {
        var result = if (preferLocal) local else remote
        val conflicts = ArrayList<Conflict<*>>()
        for (field in fields) {
            result = mergeField(field, base, local, remote, preferLocal, result, conflicts)
        }
        return Merged(result, conflicts)
    }

    private fun <V> mergeField(
        field: Field<T, V>,
        base: T?,
        local: T,
        remote: T,
        preferLocal: Boolean,
        into: T,
        conflicts: MutableList<Conflict<*>>,
    ): T {
        val l = field.get(local)
        val r = field.get(remote)
        val merged = if (base == null) {
            mergeValueWithoutBase(l, r, preferLocal, field.name)
        } else {
            mergeValue(field.get(base), l, r, preferLocal, field.name)
        }
        merged.conflict?.let { conflicts += it }
        val value = merged.value
        return field.set(into, value)
    }
}
