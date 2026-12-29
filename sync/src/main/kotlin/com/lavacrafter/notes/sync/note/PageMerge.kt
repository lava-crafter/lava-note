// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.note

import com.lavacrafter.notes.sync.merge.ValueMerge
import com.lavacrafter.notes.sync.merge.mergeMap
import com.lavacrafter.notes.sync.merge.mergeOrderedList
import com.lavacrafter.notes.sync.merge.mergeValue
import com.lavacrafter.notes.sync.merge.mergeValueWithoutBase
import kotlin.math.abs
import kotlin.math.floor

// Merging pages. Devices number strokes, images and math on their own, so the same ID can mean two
// elements, and one element can have two IDs once a merge gave it a new one. docs/sync-objects.md has the rules.

/**
 * Where new IDs come from: each is greater than every ID this device has used in the branch or that a math payload in it
 * names, also when what it names is gone, and is given once.
 */
interface NewIds {
    fun stroke(): Long
    fun image(): Long
    fun math(): Long
    fun mathGroup(): Long
}

/** The IDs inside the payload of a math widget, whose encoding only the app knows. */
interface MathPayloads {
    /** The construction the widget is a result of; the results of one share the number, and what [operationOf] and [widgetsIn] say. */
    fun groupOf(payload: ByteArray): Long?

    /** What was constructed, such as a midpoint; null without a construction. */
    fun operationOf(payload: ByteArray): String?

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
 * [baseIsLatest] false means the versions have more in common than [base] ([com.lavacrafter.notes.sync.engine.MergeRequest]):
 * a stroke or image under one ID on both sides is then one if it only moved, unless the page has another copy of it.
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
    baseIsLatest: Boolean = true,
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
    fun elements(of: (PageObject) -> List<PageElement>, newId: () -> Long, math: MathPayloads? = null, traits: (ByteArray) -> List<Any> = { emptyList() }, isEdit: (ByteArray, ByteArray) -> Likely) =
        ElementMerge(b?.let(of).orEmpty(), of(l), of(r), preferLocal, math, newId, ids::mathGroup, baseIsLatest, traits, isEdit).merge()
    return NoteObjectCodec.normalized(
        PageObject(
            meta = PageMeta(kind, width, height, background, l.meta.createdAt),
            strokes = elements(
                PageObject::strokes, ids::stroke, traits = { strokeTraits(NoteObjectCodec.decodeStroke(it).columns) },
            ) { x, y -> isStrokeEdit(NoteObjectCodec.decodeStroke(x).columns, NoteObjectCodec.decodeStroke(y).columns) },
            // An image keeps its file.
            images = elements(PageObject::images, ids::image, traits = { listOf(NoteObjectCodec.decodeImage(it).sourcePath) }) { x, y ->
                if (NoteObjectCodec.decodeImage(x).sourcePath == NoteObjectCodec.decodeImage(y).sourcePath) Likely.YES else Likely.NO
            },
            // A widget stays a construction or none, but the number of its construction can change without its ID.
            math = elements(PageObject::math, ids::math, math) { x, y ->
                val before = math.groupOf(x)
                val after = math.groupOf(y)
                if ((before == null) != (after == null)) Likely.NO else if (before != null && before == after) Likely.YES else Likely.MAYBE
            },
        ),
    )
}

private enum class Likely { YES, MAYBE, NO }

/** Within it a stroke is a dot, and all dots are alike. */
private const val DOT_SIZE = 4f

/** What moving a stroke can change in the distance between its points: positions far down a long note are rounded. */
private const val MOVE_ERROR = 0.1f

/**
 * Whether [after] is [before] edited, rather than another stroke that got its ID. An edit changes neither pressure nor
 * times, but these can be the same in two strokes: times count from the start of the stroke, and recognized shapes
 * have a point every 8 ms. Only a stroke that was moved as it is, is certain to be the same.
 */
private fun isStrokeEdit(before: StrokeColumns, after: StrokeColumns): Likely {
    if (!before.time.contentEquals(after.time) || !before.pressure.contentEquals(after.pressure)) return Likely.NO
    fun fromStart(values: FloatArray, i: Int) = values[i] - values[0]
    val points = before.x.indices
    val isDot = points.all { abs(fromStart(before.x, it)) < DOT_SIZE && abs(fromStart(before.y, it)) < DOT_SIZE }
    val moved = points.all {
        abs(fromStart(before.x, it) - fromStart(after.x, it)) <= MOVE_ERROR && abs(fromStart(before.y, it) - fromStart(after.y, it)) <= MOVE_ERROR
    }
    return if (moved && !isDot) Likely.YES else Likely.MAYBE
}

/** Two strokes of which [isStrokeEdit] is certain have one of these in common; few others do. */
private fun strokeTraits(stroke: StrokeColumns): List<Any> {
    val traits = listOf(stroke.time.contentHashCode(), stroke.pressure.contentHashCode())
    /** The whole pixels the extent can be in; that of the other stroke differs by at most twice [MOVE_ERROR]. */
    fun extents(values: FloatArray): Set<Int> {
        val extent = (values.maxOrNull() ?: 0f) - (values.minOrNull() ?: 0f)
        return setOf(floor(extent - 2 * MOVE_ERROR).toInt(), floor(extent + 2 * MOVE_ERROR).toInt())
    }
    return extents(stroke.x).flatMap { width -> extents(stroke.y).map { height -> traits + width + height } }
}

/** [page] with new IDs for what has an ID that another page of the branch uses. */
fun freeTakenIds(page: PageObject, used: BranchIds, math: MathPayloads, ids: NewIds): PageObject {
    /** The new IDs of those in [present] that are taken; not one of [named], which would then name the element that got it. */
    fun renumbered(present: Collection<Long>, use: (Long) -> IdUse, newId: () -> Long, named: Set<Long> = emptySet()): Map<Long, Long> {
        val seen = (present + named).toHashSet()
        return present.filter { use(it) != IdUse.FREE }.associateWith { newIdNotIn(seen, newId) }
    }
    fun List<PageElement>.withIds(new: Map<Long, Long>) = if (new.isEmpty()) this else map { PageElement(new[it.id] ?: it.id, it.payload) }

    val widgets = renumbered(page.math.map(PageElement::id), used::math, ids::math, page.math.flatMapTo(HashSet()) { math.widgetsIn(it.payload) })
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
 * [isEdit] tells whether the second of two different payloads under one ID is the first one edited. When in doubt and
 * both sides changed the element, both stay: one too many can be erased, a lost one is gone. It is also in doubt when
 * the page has a copy, or for math when it is not the same construction. Elements of which [isEdit] is
 * certain have one of their [traits] in common, which finds the copies; math has none.
 */
private class ElementMerge(
    base: List<PageElement>,
    local: List<PageElement>,
    remote: List<PageElement>,
    private val preferLocal: Boolean,
    private val math: MathPayloads?,
    private val newId: () -> Long,
    private val newGroup: () -> Long,
    private val baseIsLatest: Boolean,
    private val traits: (ByteArray) -> List<Any>,
    private val isEdit: (ByteArray, ByteArray) -> Likely,
) {
    private var lastToken = Long.MIN_VALUE

    /** Far from any ID, as a payload can also name elements that are not on the page. */
    private fun newToken() = lastToken++

    private class Payload(val bytes: ByteArray) {
        private val hash = bytes.contentHashCode()
        override fun equals(other: Any?) = other is Payload && hash == other.hash && bytes.contentEquals(other.bytes)
        override fun hashCode() = hash
    }

    /** What the results of one have in common; [from] is in tokens. The number alone can be of two, as it is given again. */
    private data class Construction(val number: Long, val operation: String?, val from: Set<Long>)

    private inner class Version(val elements: List<PageElement>) {
        val byId = elements.associateBy(PageElement::id)
        val groupOf: Map<Long, Long> =
            if (math == null) emptyMap() else elements.mapNotNull { e -> math.groupOf(e.payload)?.let { e.id to it } }.toMap()

        /** By element ID and by construction; those of the base are its IDs. */
        val tokens = HashMap<Long, Long>()
        val groupTokens = HashMap<Construction, Long>()

        private val named: Map<Long, Set<Long>> = if (math == null) emptyMap() else elements.associate { it.id to math.widgetsIn(it.payload) }
        fun named(element: PageElement): Set<Long> = named[element.id].orEmpty()
        fun construction(element: PageElement): Construction? = groupOf[element.id]?.let { number ->
            Construction(number, math?.operationOf(element.payload), named(element).mapTo(HashSet()) { tokens[it] ?: it })
        }

        fun constructions(): Set<Construction> = elements.mapNotNullTo(LinkedHashSet(), ::construction)

        /** The payload with tokens for IDs. */
        fun payload(element: PageElement) = payload(element, construction(element)?.let(groupTokens::get))

        /** The same without the group, to compare elements before it is known which groups are the same. */
        fun ungrouped(element: PageElement) = payload(element, 0L)

        private fun payload(element: PageElement, groupToken: Long?): Payload {
            if (math == null) return Payload(element.payload)
            val widgets = named(element).associateWith { tokens[it] ?: it }.changes()
            val group = groupOf[element.id]?.let { id -> groupToken?.let { mapOf(id to it) } }.orEmpty().changes()
            return Payload(math.withIds(element.payload, widgets, group))
        }

        fun inTokens(): Map<Long, Payload> = elements.associate { tokens.getValue(it.id) to payload(it) }
        fun order(): List<Long> = elements.map { tokens.getValue(it.id) }
        fun ids(): Map<Long, Long> = tokens.entries.associate { (id, token) -> token to id }
        fun groupIds(): Map<Long, Long> = groupTokens.entries.associate { (construction, token) -> token to construction.number }
    }

    private val base = Version(base)
    private val local = Version(local)
    private val remote = Version(remote)

    fun merge(): List<PageElement> {
        for (id in base.byId.keys) base.tokens[id] = id
        for (e in base.elements) base.construction(e)?.let { made ->
            if (made !in base.groupTokens) base.groupTokens[made] = made.number.takeIf { it !in base.groupTokens.values } ?: newToken()
        }
        val changedHere = matchWithBase(local)
        val changedThere = matchWithBase(remote)
        val sameHere = unchanged(local)
        val sameThere = unchanged(remote)
        separate(changedHere, changedThere)
        matchAdded()
        if (math != null) for (side in listOf(local, remote)) tellMissing(side)
        matchGroups()

        val b = base.inTokens()
        // A widget made from one that was taken apart has another payload now, which is no change to hold against the other side's.
        fun inTokens(side: Version, same: Set<Long>, sameOnOther: Set<Long>) =
            side.inTokens().mapValues { (token, payload) -> if (token in same && token !in sameOnOther) b.getValue(token) else payload }
        val l = inTokens(local, sameHere, sameThere)
        val r = inTokens(remote, sameThere, sameHere)
        val result = keepTogether(mergeMap(b, l, r) { _, before, x, y -> merged(before != null, before, x, y, preferLocal) })
        // An element that was removed on one side stays if the other edited it; for the order it is new then.
        val order = mergeOrderedList(base.order().filter { it !in result || (it in l && it in r) }, local.order(), remote.order(), preferLocal)
        val named = if (math == null) emptySet() else order.flatMapTo(LinkedHashSet()) { math.widgetsIn(result.getValue(it).bytes) }
        val ids = idsFor(order, named - result.keys, local.ids(), remote.ids(), base.byId.keys + local.byId.keys + remote.byId.keys, newId)
        val groups = if (math == null) emptyMap() else idsFor(
            order.mapNotNull { math.groupOf(result.getValue(it).bytes) }.distinct(), emptySet(), local.groupIds(), remote.groupIds(),
            (base.groupOf.values + local.groupOf.values + remote.groupOf.values).toSet(), newGroup,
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
     * ID, and is then found by its content. Its old ID can belong to another element since. Returns the elements
     * that have an ID of the base with other content, by that ID.
     */
    private fun matchWithBase(side: Version): Map<Long, PageElement> {
        for (id in side.byId.keys) side.tokens[id] = if (id in base.byId) id else newToken()
        fun inPlace(e: PageElement) = side.byId[e.id]?.let(side::ungrouped) == base.ungrouped(e)
        val open = base.elements.filterNot(::inPlace).byContent(base)
        val found = HashSet<Long>()
        matchInOrder(side.elements.filter { it.id !in base.byId }) { x ->
            val same = open[side.ungrouped(x)] ?: return@matchInOrder false
            // The widgets it names can have been found since.
            while (same.isNotEmpty() && inPlace(same.first())) same.removeFirst()
            val e = same.removeFirstOrNull() ?: return@matchInOrder false
            if (e.id in side.byId) side.tokens[e.id] = newToken()
            side.tokens[x.id] = e.id
            found.add(e.id)
        }
        return base.elements.filter { it.id in side.byId && it.id !in found && !inPlace(it) }.associate { it.id to side.byId.getValue(it.id) }
    }

    /** The elements of the base that [side] has as they were, by token. */
    private fun unchanged(side: Version): Set<Long> = side.elements.mapNotNullTo(HashSet()) { x ->
        val token = side.tokens.getValue(x.id)
        token.takeIf { base.byId[token]?.let(base::ungrouped) == side.ungrouped(x) }
    }

    private val byTrait by lazy { listOf(this.base, this.local, this.remote).flatMap { it.elements }.flatMap { e -> traits(e.payload).map { it to e } }.groupBy({ it.first }, { it.second }) }

    /** Whether a version of the page has [element] under another ID too. Then a new copy can have got the ID of an older one. */
    private fun hasCopy(element: PageElement): Boolean = traits(element.payload).any { trait ->
        byTrait[trait].orEmpty().any { it.id != element.id && isEdit(it.payload, element.payload) == Likely.YES }
    }

    /**
     * Takes the elements apart that only have the ID of one in the base, of those each side changed. Those a widget was
     * made from come first, as it depends on what was found for them.
     */
    private fun separate(changedHere: Map<Long, PageElement>, changedThere: Map<Long, PageElement>) {
        for (e in sourcesFirst()) {
            val l = changedHere[e.id]
            val r = changedThere[e.id]
            if (l == null && r == null) continue
            val equal = local.byId[e.id]?.let(local::ungrouped) == remote.byId[e.id]?.let(remote::ungrouped)
            val bothChanged = l != null && r != null && !equal
            fun isAnother(changed: PageElement, side: Version, other: Version) = when (isEdit(e.payload, changed.payload)) {
                Likely.NO -> true
                Likely.MAYBE -> bothChanged
                Likely.YES -> bothChanged && (hasCopy(changed) || side.construction(changed) != base.construction(e))
            } || (equal && other.tokens[e.id] != e.id) // The other side has it too, beside the one of the base.
            val here = l != null && isAnother(l, local, remote)
            val there = r != null && isAnother(r, remote, local)
            if (here) local.tokens[e.id] = newToken()
            if (there) remote.tokens[e.id] = newToken()
        }
    }

    /** The elements of the base, each after those it names in any version. A source can have the greater ID, when it got a new one. */
    private fun sourcesFirst(): List<PageElement> {
        val ids = base.byId.keys.sorted()
        if (math == null) return ids.map(base.byId::getValue)
        val order = LinkedHashSet<Long>()
        val entered = HashSet<Long>()
        val open = ArrayDeque(ids.asReversed())
        while (open.isNotEmpty()) {
            val id = open.last()
            if (entered.add(id)) {
                for (version in listOf(base, local, remote)) version.byId[id]?.let(version::named).orEmpty().filterTo(open) { it in base.byId && it !in entered }
            } else {
                order.add(open.removeLast())
            }
        }
        return order.map(base.byId::getValue)
    }

    /**
     * When a widget was taken apart, the results of one construction made from it can come from different sides, and name
     * different ones of the two. They then all take the one of the preferred side, and its group.
     */
    private fun keepTogether(result: Map<Long, Payload>): Map<Long, Payload> {
        val (preferred, other) = if (preferLocal) local to remote else remote to local
        val counterparts = HashMap<Long, Long>()
        for (id in base.byId.keys) {
            val ours = preferred.tokens[id]?.takeIf { it != id } ?: continue
            val theirs = other.tokens[id]?.takeIf { it != id } ?: continue
            if (ours != theirs) counterparts[theirs] = ours
        }
        if (math == null || counterparts.isEmpty()) return result
        val kept = counterparts.values.toHashSet()
        val together = HashMap(result)
        val numbers = local.groupIds() + remote.groupIds()
        for ((made, results) in base.elements.filter { it.id in base.groupOf }.groupBy { base.construction(it)!! }) {
            // Another construction can have got the ID of an erased result.
            fun isOfIt(payload: ByteArray) = math.operationOf(payload) == made.operation && math.groupOf(payload)?.let { numbers[it] ?: it } == made.number
            val payloads = results.mapNotNull { e -> result[e.id]?.takeIf { isOfIt(it.bytes) }?.let { e.id to it.bytes } }
            val model = payloads.firstOrNull { (_, bytes) -> math.widgetsIn(bytes).any(kept::contains) }?.second ?: continue
            val from = math.widgetsIn(model)
            val group = math.groupOf(model) ?: continue
            for ((token, bytes) in payloads) {
                val named = math.widgetsIn(bytes)
                val changes = named.filter(counterparts::containsKey).associateWith(counterparts::getValue)
                val itsGroup = math.groupOf(bytes)
                if (changes.isEmpty() || itsGroup == null || named.mapTo(HashSet()) { changes[it] ?: it } != from) continue
                together[token] = Payload(math.withIds(bytes, changes, mapOf(itsGroup to group)))
            }
        }
        return together
    }

    /** Finds the elements both sides added, for example each from a third device. */
    private fun matchAdded() {
        val open = local.elements.filter { local.tokens.getValue(it.id) !in base.byId }
        val openIds = open.mapTo(HashSet(), PageElement::id)
        val content = open.byContent(local)
        val added = remote.elements.filter { remote.tokens.getValue(it.id) !in base.byId }
        val addedIds = added.mapTo(HashSet(), PageElement::id)
        fun equal(x: PageElement, y: PageElement) = x == y || local.ungrouped(x) == remote.ungrouped(y)
        fun match(x: PageElement, y: PageElement): Boolean {
            remote.tokens[y.id] = local.tokens.getValue(x.id)
            openIds -= x.id
            return addedIds.remove(y.id)
        }
        fun sameId(y: PageElement): Boolean {
            val x = local.byId[y.id]?.takeIf { it.id in openIds } ?: return false
            return equal(x, y) && match(x, y)
        }
        var rest = added.filterNot(::sameId)
        // Not for math: two constructions made on two devices can have all their numbers in common.
        if (!baseIsLatest && math == null) {
            // With a copy each side can have pasted its own, and both got this ID.
            rest = rest.filterNot { y ->
                val x = local.byId[y.id]?.takeIf { it.id in openIds }
                x != null && isEdit(x.payload, y.payload) == Likely.YES && !hasCopy(y) && match(x, y)
            }
        }
        matchInOrder(rest) { y ->
            if (sameId(y)) return@matchInOrder true
            val same = content[remote.ungrouped(y)] ?: return@matchInOrder false
            // Those that have a match, or have one under their own ID.
            while (same.isNotEmpty() && same.first().let { x -> x.id !in openIds || (x.id in addedIds && equal(x, remote.byId.getValue(x.id))) }) same.removeFirst()
            val x = same.removeFirstOrNull() ?: return@matchInOrder false
            match(x, y)
        }
    }

    /**
     * Calls [match] for [elements] until it finds no more. A match can make the payloads that name the element equal to
     * others. In the order of their IDs a widget mostly comes after those it was made from, so that one round does.
     */
    private fun matchInOrder(elements: List<PageElement>, match: (PageElement) -> Boolean) {
        var open = elements.sortedBy(PageElement::id)
        do {
            val before = open.size
            open = open.filterNot(match)
        } while (math != null && open.size < before)
    }

    /** A widget of [side] can name an ID that is not there. Where the base's widget of that ID has another one by now, it is not the one meant. */
    private fun tellMissing(side: Version) {
        val present = side.tokens.values.toHashSet()
        for (e in side.elements) for (id in side.named(e)) if (id !in side.tokens && id in present) side.tokens[id] = newToken()
    }

    private fun List<PageElement>.byContent(side: Version): Map<Payload, ArrayDeque<PageElement>> =
        sortedBy(PageElement::id).groupByTo(HashMap()) { side.ungrouped(it) }.mapValues { ArrayDeque(it.value) }

    /** A construction is the same when it made the same widgets, or else when one in the base has its number and was made the same way from the same widgets. */
    private fun matchGroups() {
        fun match(side: Version, with: Version) {
            val idOf = with.ids()
            for (e in side.elements) {
                val other = with.byId[idOf[side.tokens.getValue(e.id)] ?: continue] ?: continue
                val token = with.groupTokens[with.construction(other) ?: continue] ?: continue
                val group = side.construction(e) ?: continue
                if (group in side.groupTokens || token in side.groupTokens.values || side.ungrouped(e) != with.ungrouped(other)) continue
                side.groupTokens[group] = token
            }
        }
        for (side in listOf(local, remote)) {
            match(side, base)
            for (group in side.constructions()) {
                val token = base.groupTokens[group] ?: continue
                if (group !in side.groupTokens && token !in side.groupTokens.values) side.groupTokens[group] = token
            }
        }
        for (group in local.constructions()) if (group !in local.groupTokens) local.groupTokens[group] = newToken()
        match(remote, local)
        for (group in remote.constructions()) if (group !in remote.groupTokens) remote.groupTokens[group] = newToken()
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
