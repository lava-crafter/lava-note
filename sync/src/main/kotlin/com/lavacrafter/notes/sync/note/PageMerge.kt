// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.note

import com.lavacrafter.notes.sync.merge.ValueMerge
import com.lavacrafter.notes.sync.merge.mergeMap
import com.lavacrafter.notes.sync.merge.mergeOrderedList
import com.lavacrafter.notes.sync.merge.mergeValue
import com.lavacrafter.notes.sync.merge.mergeValueWithoutBase

// Merging pages. Devices number strokes, images and math on their own, so the same ID can mean two
// elements, and one element can have two IDs once a merge gave it a new one. docs/sync-objects.md has the rules.

/** Where new IDs come from: each is greater than every ID this device has used in the branch, and is given once. */
interface NewIds {
    fun stroke(): Long
    fun image(): Long
    fun math(): Long
    fun mathGroup(): Long
}

/** The IDs inside the payload of a math widget, whose encoding only the app knows. */
interface MathPayloads {
    /** The construction the widget is a result of; the results of one share the number. */
    fun groupOf(payload: ByteArray): Long?

    /** The widgets the payload names, such as the points a line was made from. They need not exist any more. */
    fun widgetsIn(payload: ByteArray): Set<Long>

    /**
     * [payload] with every ID of a widget on a page replaced as [widgets] says, and its group as [groups]
     * says; an ID they do not name stays. Throws [NoteObjectFormatException] for a payload it cannot read.
     */
    fun withIds(payload: ByteArray, widgets: Map<Long, Long>, groups: Map<Long, Long>): ByteArray
}

/** How the other pages of the branch use an ID. */
enum class IdUse {
    FREE,

    /** Used on a page of which the peer has the same version, or which it deleted since. */
    SETTLED,

    /**
     * Used on a page of which one of the devices has a version that the other still has to get; the ID can be free
     * then. Not for a page that is itself waiting ([receivePage]) for the one the question is about, directly
     * or through others: that is [SETTLED], or strokes that changed places between two pages would wait forever.
     */
    UNSETTLED,
}

/** The IDs in use on the other pages of the branch. */
interface BranchIds {
    fun stroke(id: Long): IdUse
    fun image(id: Long): IdUse
    fun math(id: Long): IdUse
    fun mathGroup(id: Long): IdUse
}

/**
 * Merges two versions of one page that both come from [base], null when there is no common version; then
 * the result has what is on either. Elements the sides added under the same ID both stay: the peer's keeps the
 * ID, because its next version will use it, and this side's gets one of [ids].
 *
 * Swapping the sides and negating [preferLocal] gives the same page, except for which elements get new IDs.
 */
fun mergePages(
    base: PageObject?,
    local: PageObject,
    remote: PageObject,
    preferLocal: Boolean,
    math: MathPayloads,
    ids: NewIds,
): PageObject {
    require(local.meta.createdAt == remote.meta.createdAt) { "not two versions of one page" }
    val b = base?.let(NoteObjectCodec::normalized)
    val l = NoteObjectCodec.normalized(local)
    val r = NoteObjectCodec.normalized(remote)
    if (l == r || r == b) return l
    if (l == b) return r

    fun <T> field(get: (PageMeta) -> T): T = merged(b != null, b?.meta?.let(get), get(l.meta), get(r.meta), preferLocal)
    val (width, height) = field { it.width to it.height }
    val (kind, background) = field { it.kind to it.background }
    fun elements(of: (PageObject) -> List<PageElement>, newId: () -> Long, math: MathPayloads? = null, canBeSame: (ByteArray, ByteArray) -> Boolean) =
        ElementMerge(b?.let(of).orEmpty(), of(l), of(r), preferLocal, math, newId, ids::mathGroup, canBeSame).merge()
    return NoteObjectCodec.normalized(
        PageObject(
            meta = PageMeta(kind, width, height, background, l.meta.createdAt),
            // Editing a stroke moves its points but keeps their times, and an image keeps its file.
            strokes = elements(PageObject::strokes, ids::stroke) { x, y ->
                NoteObjectCodec.decodeStroke(x).columns.time.contentEquals(NoteObjectCodec.decodeStroke(y).columns.time)
            },
            images = elements(PageObject::images, ids::image) { x, y ->
                NoteObjectCodec.decodeImage(x).sourcePath == NoteObjectCodec.decodeImage(y).sourcePath
            },
            math = elements(PageObject::math, ids::math, math) { x, y -> math.groupOf(x) == math.groupOf(y) },
        ),
    )
}

/** [page] with new IDs for what has an ID that another page of the branch uses. */
fun freeTakenIds(page: PageObject, used: BranchIds, math: MathPayloads, ids: NewIds): PageObject {
    /** The new IDs of those in [present] that are taken. */
    fun renumbered(present: Collection<Long>, use: (Long) -> IdUse, newId: () -> Long): Map<Long, Long> {
        val seen = present.toHashSet()
        return present.filter { use(it) != IdUse.FREE }.associateWith { newIdNotIn(seen, newId) }
    }
    fun List<PageElement>.withIds(new: Map<Long, Long>) = if (new.isEmpty()) this else map { PageElement(new[it.id] ?: it.id, it.payload) }

    val widgets = renumbered(page.math.map(PageElement::id), used::math, ids::math)
    val groups = renumbered(page.math.mapNotNull { math.groupOf(it.payload) }.distinct(), used::mathGroup, ids::mathGroup)
    return page.copy(
        strokes = page.strokes.withIds(renumbered(page.strokes.map(PageElement::id), used::stroke, ids::stroke)),
        images = page.images.withIds(renumbered(page.images.map(PageElement::id), used::image, ids::image)),
        math = if (widgets.isEmpty() && groups.isEmpty()) page.math
        else page.math.withIds(widgets).map { PageElement(it.id, math.withIds(it.payload, widgets, groups)) },
    )
}

/**
 * What to store for [page], a version of the peer's that replaces this device's; null to leave it for a later
 * session. IDs of the page that are in use on other pages get new ones, which makes the page differ from the
 * peer's: record it as a change made here.
 *
 * Only the device with the smaller ID ([smallerDevice]) does so while the other page can still change; the
 * other one waits for that, or for the version of the other page from which the element moved here. If both gave new
 * IDs, they would give the same ones, and again to get rid of those.
 */
fun receivePage(page: PageObject, used: BranchIds, smallerDevice: Boolean, math: MathPayloads, ids: NewIds): PageObject? {
    fun waits(use: IdUse) = !smallerDevice && use == IdUse.UNSETTLED
    val wait = page.strokes.any { waits(used.stroke(it.id)) } || page.images.any { waits(used.image(it.id)) } ||
        page.math.any { element -> waits(used.math(element.id)) || math.groupOf(element.payload)?.let { waits(used.mathGroup(it)) } == true }
    return if (wait) null else freeTakenIds(page, used, math, ids)
}

/** [mergeValue], or [mergeValueWithoutBase] when there is no base; the value that lost is dropped. */
private fun <T> merged(hasBase: Boolean, base: T?, local: T, remote: T, preferLocal: Boolean): T {
    val merge: ValueMerge<T?> = if (hasBase) mergeValue(base, local, remote, preferLocal) else mergeValueWithoutBase(local, remote, preferLocal)
    @Suppress("UNCHECKED_CAST")
    return merge.value as T
}

private fun newIdNotIn(seen: MutableSet<Long>, newId: () -> Long): Long {
    while (true) newId().let { if (seen.add(it)) return it }
}

/**
 * Merges the elements of one kind. IDs are not compared directly: every element first gets a token, which is
 * the same in two versions exactly when it is the same element. The versions are merged in tokens, also
 * inside the payloads of math widgets, and the tokens of the result then get IDs.
 *
 * [canBeSame] tells whether two different payloads can be versions of one element.
 */
private class ElementMerge(
    base: List<PageElement>,
    local: List<PageElement>,
    remote: List<PageElement>,
    private val preferLocal: Boolean,
    private val math: MathPayloads?,
    private val newId: () -> Long,
    private val newGroup: () -> Long,
    private val canBeSame: (ByteArray, ByteArray) -> Boolean,
) {
    private var lastToken = Long.MIN_VALUE

    /** Far from any ID, as a payload can also name elements that are not on the page. */
    private fun newToken() = lastToken++

    private class Payload(val bytes: ByteArray) {
        private val hash = bytes.contentHashCode()
        override fun equals(other: Any?) = other is Payload && hash == other.hash && bytes.contentEquals(other.bytes)
        override fun hashCode() = hash
    }

    private inner class Version(val elements: List<PageElement>) {
        val byId = elements.associateBy(PageElement::id)
        val groupOf: Map<Long, Long> =
            if (math == null) emptyMap() else elements.mapNotNull { e -> math.groupOf(e.payload)?.let { e.id to it } }.toMap()

        /** By element ID and by group; those of the base are its IDs. */
        val tokens = HashMap<Long, Long>()
        val groupTokens = HashMap<Long, Long>()

        /** The payload with tokens for IDs. */
        fun payload(element: PageElement) = payload(element, groupTokens)

        /** The same without the group, to compare elements before it is known which groups are the same. */
        fun ungrouped(element: PageElement) = payload(element, groupOf[element.id]?.let { mapOf(it to 0L) }.orEmpty())

        private fun payload(element: PageElement, groups: Map<Long, Long>) =
            Payload(math?.withIds(element.payload, tokens.changes(), groups.changes()) ?: element.payload)

        fun inTokens(): Map<Long, Payload> = elements.associate { tokens.getValue(it.id) to payload(it) }
        fun order(): List<Long> = elements.map { tokens.getValue(it.id) }
        fun ids(): Map<Long, Long> = tokens.entries.associate { (id, token) -> token to id }
        fun groupIds(): Map<Long, Long> = groupTokens.entries.associate { (id, token) -> token to id }
    }

    private val base = Version(base)
    private val local = Version(local)
    private val remote = Version(remote)

    fun merge(): List<PageElement> {
        for (id in base.byId.keys) base.tokens[id] = id
        for (group in base.groupOf.values) base.groupTokens[group] = group
        matchWithBase(local)
        matchWithBase(remote)
        matchAdded()
        if (math != null) for (side in listOf(local, remote)) tellMissing(side, math)
        matchGroups()

        val b = base.inTokens()
        val l = local.inTokens()
        val r = remote.inTokens()
        val result = mergeMap(b, l, r) { _, before, x, y -> merged(before != null, before, x, y, preferLocal) }
        // An element that was removed on one side stays if the other edited it; for the order it is new then.
        val order = mergeOrderedList(base.order().filter { it !in result || (it in l && it in r) }, local.order(), remote.order(), preferLocal)
        val named = if (math == null) emptySet() else order.flatMapTo(LinkedHashSet()) { math.widgetsIn(result.getValue(it).bytes) }
        val ids = idsFor(order, named - result.keys, local.ids(), remote.ids(), base.byId.keys + local.byId.keys + remote.byId.keys, newId)
        val groups = if (math == null) emptyMap() else idsFor(
            order.mapNotNull { math.groupOf(result.getValue(it).bytes) }.distinct(), emptySet(), local.groupIds(), remote.groupIds(),
            base.groupTokens.keys + local.groupTokens.keys + remote.groupTokens.keys, newGroup,
        )
        val newIds = ids.changes()
        val newGroups = groups.changes()
        return order.map { token ->
            val payload = result.getValue(token).bytes
            PageElement(ids.getValue(token), math?.withIds(payload, newIds, newGroups) ?: payload)
        }
    }

    /**
     * Gives the elements of [side] that are in the base its tokens. An element is where it was, or it got a new
     * ID, and is then found by its content. Its old ID can belong to another element since.
     */
    private fun matchWithBase(side: Version) {
        for (id in side.byId.keys) side.tokens[id] = if (id in base.byId) id else newToken()
        var open = base.elements
        do {
            open = open.filter { e -> side.byId[e.id]?.let(side::ungrouped) != base.ungrouped(e) }
            val added = side.elements.filter { it.id !in base.byId && side.tokens.getValue(it.id) !in base.byId }.byContent(side)
            val found = open.mapNotNull { e -> added.take(base.ungrouped(e))?.let { e.id to it.id } }.toMap()
            for ((id, newId) in found) {
                if (id in side.byId) side.tokens[id] = newToken()
                side.tokens[newId] = id
            }
            open = open.filter { it.id !in found }
            // The payloads that name these elements can be equal now.
        } while (math != null && found.isNotEmpty())
        for (e in open) {
            val same = side.byId[e.id]?.takeIf { side.tokens[it.id] == e.id } ?: continue
            if (!canBeSame(e.payload, same.payload)) side.tokens[same.id] = newToken()
        }
    }

    /** Finds the elements both sides added, for example each from a third device. */
    private fun matchAdded() {
        val shared = HashSet<Long>()
        fun added(side: Version) = side.elements.filter { side.tokens.getValue(it.id).let { token -> token !in base.byId && token !in shared } }
        fun match(x: PageElement, y: PageElement) {
            val token = local.tokens.getValue(x.id)
            remote.tokens[y.id] = token
            shared += token
        }
        do {
            val before = shared.size
            val theirs = added(remote).associateBy(PageElement::id)
            for (e in added(local)) theirs[e.id]?.let { if (e == it || local.ungrouped(e) == remote.ungrouped(it)) match(e, it) }
            val rest = added(remote).byContent(remote)
            for (e in added(local).sortedBy(PageElement::id)) rest.take(local.ungrouped(e))?.let { match(e, it) }
        } while (math != null && shared.size > before)
    }

    /** A widget of [side] can name an ID that is not there. Where the base's widget of that ID has another one by now, it is not the one meant. */
    private fun tellMissing(side: Version, math: MathPayloads) {
        val present = side.tokens.values.toHashSet()
        for (e in side.elements) for (id in math.widgetsIn(e.payload)) if (id !in side.tokens && id in present) side.tokens[id] = newToken()
    }

    private fun List<PageElement>.byContent(side: Version): Map<Payload, ArrayDeque<PageElement>> =
        sortedBy(PageElement::id).groupByTo(HashMap()) { side.ungrouped(it) }.mapValues { ArrayDeque(it.value) }

    private fun Map<Payload, ArrayDeque<PageElement>>.take(payload: Payload): PageElement? = get(payload)?.removeFirstOrNull()

    /** A group is the same when it made the same widgets, or else when it has the same number as in the base. */
    private fun matchGroups() {
        fun match(side: Version, with: Version) {
            val idOf = with.ids()
            for (e in side.elements) {
                val other = with.byId[idOf[side.tokens.getValue(e.id)] ?: continue] ?: continue
                val token = with.groupTokens[with.groupOf[other.id] ?: continue] ?: continue
                val group = side.groupOf[e.id] ?: continue
                if (group in side.groupTokens || token in side.groupTokens.values || side.ungrouped(e) != with.ungrouped(other)) continue
                side.groupTokens[group] = token
            }
        }
        for (side in listOf(local, remote)) {
            match(side, base)
            for (group in side.groupOf.values) {
                if (group !in side.groupTokens && group in base.groupTokens && group !in side.groupTokens.values) side.groupTokens[group] = group
            }
        }
        for (group in local.groupOf.values) if (group !in local.groupTokens) local.groupTokens[group] = newToken()
        match(remote, local)
        for (group in remote.groupOf.values) if (group !in remote.groupTokens) remote.groupTokens[group] = newToken()
    }

    /**
     * The ID of every token in [used]. With one on each side the greater one is newer, since new IDs only grow. When two
     * claim an ID, the one both sides have it for keeps it, then the peer's. The tokens in [gone] are those
     * that payloads still name although the element is not in the result: they must not get the ID of one that is.
     */
    private fun idsFor(
        used: List<Long>, gone: Set<Long>, local: Map<Long, Long>, remote: Map<Long, Long>, seen: Set<Long>, newId: () -> Long,
    ): Map<Long, Long> {
        val claims = used.sortedBy { token ->
            val l = local[token]
            val r = remote[token]
            if (l == r) 0 else if (l == null) 1 else if (r != null) 2 else 3
        } + gone
        val taken = HashSet<Long>()
        val ids = HashMap<Long, Long>()
        for (token in claims) {
            val id = listOfNotNull(local[token], remote[token]).maxOrNull() ?: token
            if (taken.add(id)) ids[token] = id
        }
        val unavailable = (seen + taken).toHashSet()
        for (token in used + gone) if (token !in ids) ids[token] = newIdNotIn(unavailable, newId)
        return ids
    }
}

private fun Map<Long, Long>.changes(): Map<Long, Long> = if (all { it.key == it.value }) emptyMap() else filter { it.key != it.value }
