// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.note

import com.lavacrafter.notes.sync.engine.Device
import com.lavacrafter.notes.sync.engine.FakeRepository
import com.lavacrafter.notes.sync.engine.Link
import com.lavacrafter.notes.sync.engine.MergeOutcome
import com.lavacrafter.notes.sync.engine.MergeRequest
import com.lavacrafter.notes.sync.engine.TestClock
import com.lavacrafter.notes.sync.engine.WriteResult
import com.lavacrafter.notes.sync.engine.assertConverged
import com.lavacrafter.notes.sync.merge.TieBreak
import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.model.Ordering
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One note of one branch, stored as its objects, with what storing them for real has to do around a merge. */
private class NoteRepository(val ids: TestIds) : FakeRepository() {
    lateinit var device: Device
    var peer = ""

    /** The note is on screen: nothing is written or merged. */
    var open = false

    private val merge = NoteObjectMerge(TestMath)

    /** Written with other content than the peer's, to be reported as a change made here. */
    val changed = LinkedHashSet<ObjectKey>()
    val changeFirst = LinkedHashSet<LocalChange>()

    fun pageKey(id: Long) = NoteObjectKey.Page("n", "main", id).toObjectKey()
    val listKey = NoteObjectKey.PageList("n", "main").toObjectKey()

    fun page(id: Long): PageObject? = objects[pageKey(id)]?.let(NoteObjectCodec::decodePage)
    fun list(): PageListObject = objects[listKey]?.let(NoteObjectCodec::decodePageList) ?: PageListObject()
    fun pageIds(): List<Long> = objects.keys.mapNotNull { (NoteObjectKey.parse(it) as? NoteObjectKey.Page)?.pageId }

    private val smaller get() = TieBreak.compareDeviceIds(device.id, peer) < 0

    /** The peer's version of [key] includes the one here. */
    private fun seenByPeer(key: ObjectKey): Boolean {
        if (key in changed) return false
        val theirs = device.state.peerRecord(peer, key) ?: return false
        return theirs.version.dominates(device.state.localRecord(key)?.version ?: return false)
    }

    /** Both devices have the same version. */
    private fun settled(key: ObjectKey) =
        key !in changed && device.state.peerRecord(peer, key)?.version == device.state.localRecord(key)?.version

    /** The pages that waited in this session, each with those whose IDs it needs. */
    private val waiting = HashMap<ObjectKey, Set<ObjectKey>>()

    fun startSession(with: String) {
        peer = with
        waiting.clear()
    }

    private fun waits(page: ObjectKey, on: ObjectKey): Boolean {
        val seen = hashSetOf(page)
        val next = ArrayDeque(seen)
        while (next.isNotEmpty()) for (one in waiting[next.removeFirst()].orEmpty()) if (one == on) return true else if (seen.add(one)) next += one
        return false
    }

    /** What the pages beside [key] use, with the page it is on. */
    private fun idsBeside(key: ObjectKey): Map<Pair<String, Long>, ObjectKey> =
        pageIds().map(::pageKey).filter { it != key }.flatMap { other -> idsOn(NoteObjectCodec.decodePage(objects.getValue(other))).map { it to other } }.toMap()

    private fun use(key: ObjectKey, ids: Map<Pair<String, Long>, ObjectKey>) = TestUse { kind, id ->
        val other = ids[kind to id]
        when {
            other == null -> IdUse.FREE
            settled(other) -> IdUse.SETTLED
            device.state.peerRecord(peer, other)?.deleted == true && seenByPeer(other) -> IdUse.SETTLED
            waits(other, on = key) -> IdUse.SETTLED
            else -> IdUse.UNSETTLED
        }
    }

    private fun idsOn(page: PageObject): Set<Pair<String, Long>> =
        (page.strokes.map { "stroke" to it.id } + page.images.map { "image" to it.id } + page.math.map { "math" to it.id } +
            page.math.mapNotNull { e -> e.widget().group?.let { "group" to it } }).toSet()

    override fun write(key: ObjectKey, expected: ContentHash?, content: ByteArray?): WriteResult {
        if (open) return WriteResult.DEFERRED
        if (objects[key]?.let(ContentHash::of) != expected) return WriteResult.STALE
        val stored = when (val name = NoteObjectKey.parse(key)) {
            is NoteObjectKey.Page -> if (content == null) {
                // A branch is never without a page.
                if (list().pages.none { it.pageId != name.pageId && pageKey(it.pageId) in objects }) return WriteResult.DEFERRED
                null
            } else {
                val received = NoteObjectCodec.decodePage(content)
                ids.raiseAbove(received)
                val beside = idsBeside(key)
                val page = receivePage(received, use(key, beside), smaller, TestMath, ids)
                if (page == null) {
                    waiting[key] = idsOn(received).mapNotNullTo(HashSet()) { beside[it] }
                    return WriteResult.DEFERRED
                }
                NoteObjectCodec.encode(page)
            }
            is NoteObjectKey.PageList -> {
                val result = reconciled(NoteObjectCodec.decodePageList(content!!))
                if (result.missing.isNotEmpty()) return WriteResult.DEFERRED
                if (result.list.pages.isEmpty()) {
                    if (smaller) changeFirst += LocalChange.AddPage
                    return WriteResult.DEFERRED
                }
                NoteObjectCodec.encode(result.list)
            }
            else -> error("$key")
        }
        val result = super.write(key, expected, stored)
        if (!stored.contentEquals(content)) changed += key
        assertIdsAreUnique()
        return result
    }

    private fun reconciled(list: PageListObject): PageListReconcile {
        val held = pageIds().filter { id ->
            val theirs = device.state.peerRecord(peer, pageKey(id))
            !(theirs != null && theirs.deleted && seenByPeer(pageKey(id)))
        }.map { PageListEntry(it, page(it)!!.meta.createdAt) }.toSet()
        val deleted = device.state.localRecordsAfter(0).filter { it.deleted && !comesBack(it.key) }
            .mapNotNull { (NoteObjectKey.parse(it.key) as? NoteObjectKey.Page)?.pageId }.toSet()
        // An entry for a page that another one has replaced on both devices would wait for its page forever.
        val pages = list.pages.map { entry ->
            val created = page(entry.pageId)?.meta?.createdAt
            if (created != null && settled(pageKey(entry.pageId))) entry.copy(createdAt = created) else entry
        }
        return reconcilePageList(list.copy(pages = pages), list(), held, deleted)
    }

    /**
     * A page that came back can be missing from a list that both devices already have, so that none is written any
     * more: the list to store then, after a session that left nothing for later.
     */
    fun completed(): PageListObject? = reconciled(list()).takeIf { smaller && !open && it.missing.isEmpty() && it.list != list() }?.list

    /** Deleted here, but the peer has a version that is not. */
    private fun comesBack(key: ObjectKey): Boolean {
        val theirs = device.state.peerRecord(peer, key) ?: return false
        val order = device.state.localRecord(key)!!.version.compare(theirs.version)
        return !theirs.deleted && (order == Ordering.BEFORE || order == Ordering.CONCURRENT)
    }

    override fun merge(request: MergeRequest): MergeOutcome {
        if (open) return MergeOutcome.Deferred
        merges++
        request.remote.content?.takeIf { NoteObjectKey.parse(request.key) is NoteObjectKey.Page }?.let { ids.raiseAbove(NoteObjectCodec.decodePage(it)) }
        return when (val outcome = merge.merge(request, use(request.key, idsBeside(request.key)), ids)) {
            is NoteMergeOutcome.Merged -> MergeOutcome.Merged(outcome.content)
            is NoteMergeOutcome.ChangeFirst -> MergeOutcome.Deferred.also { changeFirst += outcome.change }
            NoteMergeOutcome.Deferred -> error("${request.key} cannot be merged")
        }
    }

    /** A stroke whose ID is on two pages would be taken off the first one. */
    fun assertIdsAreUnique() {
        val seen = HashSet<Pair<String, Long>>()
        for (id in pageIds()) for (used in idsOn(page(id)!!)) assertTrue("${device.id}: $used is on two pages", seen.add(used))
    }
}

/**
 * Whole notes through real sessions: devices that draw, edit, erase, move and delete at once, lose connections and
 * have the note open while others sync. In the end they must agree, and nothing may be lost that nobody deleted.
 */
class NoteSyncTest {
    private val clock = TestClock()

    /** [Drawn.mark] of everything drawn, and of what someone erased or deleted with its page. */
    private class Ink {
        var last = 0
        val erased = HashSet<Int>()
        val widgets = HashSet<Int>()

        /**
         * The pages each stroke was on; it does not return to one. A device can learn that a stroke left a page, from a
         * third one or in a session that broke off before the other side knew, and draw on. When the
         * stroke is back by the next merge, the common version is still the one from before it left,
         * and it looks like a stroke that stayed and that the first device erased.
         */
        val left = HashMap<Int, HashSet<Long>>()
    }

    private inner class Notebook(id: String, instance: Long, private val ink: Ink, ids: TestIds) {
        val notes = NoteRepository(ids)
        val device = Device(id, instance, instance + 1000, clock, notes).also { notes.device = it }
        var link: Link? = null
        private var lastPage = 0L

        fun put(key: ObjectKey, content: ByteArray?) {
            if (content == null) notes.objects.remove(key) else notes.objects[key] = content
            report(key)
        }

        private fun report(key: ObjectKey) {
            val content = notes.objects[key]
            link?.report(device, key, content, clock()) ?: device.index.recordLocalChange(key, content)
        }

        /** Reports what was stored differently than received. */
        fun flush() {
            while (notes.changed.isNotEmpty()) notes.changed.first().let { notes.changed -= it; report(it) }
        }

        fun put(id: Long, page: PageObject) = put(notes.pageKey(id), NoteObjectCodec.encode(page))
        fun put(list: List<PageListEntry>) = put(notes.listKey, NoteObjectCodec.encode(PageListObject(pages = list)))

        fun addPage(at: Int = notes.list().pages.size): Long {
            lastPage = maxOf(lastPage, notes.list().pages.maxOfOrNull { it.pageId } ?: 0, notes.pageIds().maxOrNull() ?: 0) + 1
            val created = clock()
            put(lastPage, PageObject(meta = PageMeta(width = 1f, height = 1f, createdAt = created)))
            val pages = notes.list().pages
            put(pages.take(at) + PageListEntry(lastPage, created) + pages.drop(at))
            return lastPage
        }

        fun pages() = notes.list().pages.map { it.pageId }.filter { notes.page(it) != null }

        fun draw(page: Long): Int {
            val mark = ++ink.last
            notes.page(page)!!.let { put(page, it.copy(strokes = it.strokes + stroke(notes.ids.stroke(), mark))) }
            return mark
        }

        fun move(stroke: Long, from: Long, to: Long) {
            val source = notes.page(from)!!
            val moved = source.strokes.first { it.id == stroke }
            put(from, source.copy(strokes = source.strokes - moved))
            notes.page(to)!!.let { put(to, it.copy(strokes = it.strokes + moved)) }
        }

        fun restart() = notes.ids.restartStrokes(notes.pageIds().map { notes.page(it)!! })

        fun deletePage(id: Long) {
            notes.page(id)!!.let { page -> ink.erased += page.strokes.map { it.strokeDrawn().mark } + page.images.map { it.imageDrawn().mark } + page.math.map { it.widget().drawn.mark } }
            put(notes.pageKey(id), null)
            put(notes.list().pages.filter { it.pageId != id })
        }

        fun edit(random: Random) {
            val pages = pages()
            if (pages.isEmpty()) return
            val id = pages.random(random)
            val page = notes.page(id)!!
            val stroke = page.strokes.randomOrNull(random)
            when (random.nextInt(22)) {
                in 0..7 -> draw(id)
                8 -> put(id, page.copy(images = page.images + image(notes.ids.image(), Drawn(++ink.last))))
                9, 10 -> {
                    val sources = page.math.shuffled(random).take(1)
                    val group = notes.ids.mathGroup()
                    val made = List(2) {
                        Widget(Drawn((++ink.last).also(ink.widgets::add)), sources.map { it.id }, sources.map { it.widget().drawn.mark }, group, ink.last - it).element(notes.ids.math())
                    }
                    put(id, page.copy(math = page.math + made))
                }
                11, 12, 13 -> if (stroke != null) {
                    val edited = stroke(stroke.id, stroke.strokeDrawn().copy(version = random.nextInt(1, 1000)))
                    put(id, page.copy(strokes = page.strokes.map { if (it == stroke) edited else it }))
                }
                14, 15 -> if (stroke != null) {
                    ink.erased += stroke.strokeDrawn().mark
                    put(id, page.copy(strokes = page.strokes - stroke))
                }
                16, 17 -> if (stroke != null && pages.size > 1) {
                    val to = (pages - id).random(random)
                    val left = ink.left.getOrPut(stroke.strokeDrawn().mark) { HashSet() }
                    if (notes.page(to)!!.meta.createdAt !in left) {
                        left += page.meta.createdAt
                        move(stroke.id, id, to)
                    }
                }
                18 -> addPage(random.nextInt(notes.list().pages.size + 1))
                19 -> if (pages.size > 1) deletePage(id)
                20 -> put(notes.list().pages.shuffled(random))
                else -> put(id, page.copy(meta = page.meta.copy(width = random.nextInt(1, 9).toFloat())))
            }
        }

        /** Makes the changes that merges asked for, as after a session. */
        fun changeFirst() {
            val changes = notes.changeFirst.toList()
            notes.changeFirst.clear()
            for (change in changes) when (change) {
                is LocalChange.RenumberPages -> for (id in change.pageIds) {
                    val page = notes.page(id) ?: continue
                    val pages = notes.list().pages
                    val entry = PageListEntry(id, page.meta.createdAt)
                    if (entry !in pages && pages.any { it.pageId == id }) {
                        // The peer's page has replaced the one here since, which has another ID by now. Only the list is behind.
                        put(pages.map { if (it.pageId == id) entry else it })
                        continue
                    }
                    lastPage = maxOf(lastPage, notes.pageIds().max(), notes.list().pages.maxOf { it.pageId }) + 1
                    put(notes.pageKey(id), null)
                    put(lastPage, page)
                    val moved = entry.copy(pageId = lastPage)
                    put(if (entry in pages) pages.map { if (it == entry) moved else it } else pages + moved)
                }
                LocalChange.AddPage -> addPage()
                LocalChange.AddBranch -> error("no branches here")
            }
        }

        fun marks(): List<Int> = notes.pageIds().map { notes.page(it)!! }.flatMap { page ->
            page.strokes.map { it.strokeDrawn().mark } + page.images.map { it.imageDrawn().mark } + page.math.map { it.widget().drawn.mark }
        }
    }

    /** Runs a session; with [chaos] there are edits in it and it can break off. */
    private fun session(x: Notebook, y: Notebook, random: Random, chaos: Boolean = false): Link {
        x.notes.startSession(y.device.id)
        y.notes.startSession(x.device.id)
        val link = Link(x.device, y.device, random)
        val both = listOf(x, y)
        both.forEach { it.link = link }
        while (true) {
            both.forEach { it.flush() }
            if (chaos && random.nextInt(100) < 6) both.random(random).edit(random)
            if (chaos && random.nextInt(100) < 2) break
            if (!link.step()) {
                assertNull(link.failure)
                assertTrue(link.finished)
                break
            }
            assertNull(link.failure)
        }
        for (one in both) {
            one.link = null
            one.flush()
            one.changeFirst()
        }
        if (link.finished && link.sessionA.deferredKeys.isEmpty() && link.sessionB.deferredKeys.isEmpty()) {
            for (one in both) one.notes.completed()?.let { one.put(it.pages) }
        }
        return link
    }

    /** Syncs every pair until nothing moves any more. */
    private fun settle(books: List<Notebook>, random: Random, maxRounds: Int) {
        var rounds = 0
        do {
            val before = books.map { it.device.state.localSequence }
            var sent = 0
            for (i in books.indices) for (j in i + 1 until books.size) {
                val link = session(books[i], books[j], random)
                sent += link.sessionA.stats.recordsSent + link.sessionB.stats.recordsSent
            }
            assertTrue("settles within $maxRounds rounds", ++rounds <= maxRounds)
        } while (sent > 0 || before != books.map { it.device.state.localSequence })
        assertConverged(*books.map { it.device }.toTypedArray())
        val notes = books.first().notes
        notes.assertIdsAreUnique()
        assertEquals("the pages listed are those there are", notes.list().pages.map { it.pageId }.toSet(), notes.pageIds().toSet())
        for (entry in notes.list().pages) assertEquals(entry.createdAt, notes.page(entry.pageId)!!.meta.createdAt)
    }

    private fun books(count: Int, ink: Ink, ids: () -> TestIds = ::TestIds): List<Notebook> {
        val books = List(count) { Notebook("dev-$it", it * 10L + 1, ink, ids()) }
        books[0].addPage()
        books[0].addPage()
        for (other in books.drop(1)) session(books[0], other, Random(1))
        return books
    }

    private fun randomDevices(count: Int, seeds: Int, turns: Int, maxRounds: Int) = forSeeds(seeds) { seed ->
        val random = Random(seed)
        val ink = Ink()
        val books = books(count, ink)
        repeat(turns) {
            repeat(random.nextInt(8)) { books.random(random).edit(random) }
            if (random.nextInt(4) == 0) books.random(random).restart()
            val (x, y) = books.shuffled(random)
            for (one in listOf(x, y)) one.notes.open = random.nextInt(4) == 0
            session(x, y, random, chaos = true)
            for (one in books) one.notes.open = false
        }
        settle(books, random, maxRounds)
        // Unlike a stroke or an image, a math widget has nothing that tells it from an edit of another one that had its ID.
        // Among three devices that replaces one now and then.
        val replaceable = if (count > 2) ink.widgets else emptySet()
        assertEquals("lost", emptySet<Int>(), (1..ink.last).toSet() - ink.erased - replaceable - books[0].marks().toSet())
    }

    @Test
    fun twoDevicesAgreeAndLoseNothing() = randomDevices(count = 2, seeds = 150, turns = 12, maxRounds = 12)

    @Test
    fun threeDevicesAgreeAndLoseNothing() = randomDevices(count = 3, seeds = 100, turns = 16, maxRounds = 12)

    /** The device was restarted in between, and the other one moved the erased stroke. */
    @Test
    fun aStrokeDrawnUnderTheIdOfAnErasedOneIsNotLost() {
        for (eraser in 0..1) for (movesLast in listOf(true, false)) {
            val random = Random(1)
            val books = books(2, Ink())
            val (one, other) = books[eraser] to books[1 - eraser]
            val page = one.pages().first()
            one.draw(page)
            settle(books, random, maxRounds = 3)
            fun replace() {
                one.notes.page(page)!!.let { one.put(page, it.copy(strokes = emptyList())) }
                one.restart()
                one.draw(page)
            }
            fun move() = other.notes.page(page)!!.let { other.put(page, it.copy(strokes = listOf(stroke(it.strokes.single().id, mark = 1, version = 5)))) }
            if (movesLast) { replace(); move() } else { move(); replace() }
            settle(books, random, maxRounds = 4)
            assertEquals(setOf(Drawn(1, 5), Drawn(2)), books[0].notes.page(page)!!.strokes.map { it.strokeDrawn() }.toSet())
        }
    }

    @Test
    fun aStrokeThatCameThroughAThirdDeviceIsNotDoubledWhenItMoves() {
        for (order in listOf(listOf(0, 1, 2), listOf(1, 0, 2), listOf(1, 2, 0), listOf(2, 1, 0))) {
            val random = Random(1)
            val books = books(3, Ink())
            val (a, b, c) = order.map(books::get)
            val page = a.pages().last()
            b.draw(page)
            session(b, c, random)
            session(c, a, random)
            b.notes.page(page)!!.let { b.put(page, it.copy(strokes = listOf(stroke(it.strokes.single().id, mark = 1, version = 5)))) }
            a.draw(page)
            session(a, b, random)
            settle(books, random, maxRounds = 3)
            assertEquals(setOf(Drawn(1, 5), Drawn(2)), a.notes.page(page)!!.strokes.map { it.strokeDrawn() }.toSet())
            assertEquals(2, a.marks().size)
        }
    }

    /**
     * As long as no two devices give one ID. With that, a stroke that got a new ID on one device and was moved there
     * is not recognized in one moved under the old ID, and both stay.
     */
    @Test
    fun threeDevicesDoubleNothing() = forSeeds(300) { seed ->
        val random = Random(seed)
        val ids = TestIds()
        val books = books(3, Ink()) { ids }
        repeat(5) {
            repeat(random.nextInt(1, 5)) {
                val one = books.random(random)
                val id = one.pages().random(random)
                val page = one.notes.page(id)!!
                val stroke = page.strokes.randomOrNull(random)
                when (random.nextInt(4)) {
                    0 -> if (stroke != null) one.put(id, page.copy(strokes = page.strokes - stroke))
                    1 -> if (stroke != null) {
                        val moved = stroke(stroke.id, stroke.strokeDrawn().copy(version = random.nextInt(1, 1000)))
                        one.put(id, page.copy(strokes = page.strokes.map { if (it == stroke) moved else it }))
                    }
                    else -> one.draw(id)
                }
            }
            val (x, y) = books.shuffled(random)
            session(x, y, random)
        }
        settle(books, random, maxRounds = 12)
        assertEquals("twice", books[0].marks().distinct().sorted(), books[0].marks().sorted())
    }

    /** The peer has the note open and draws on while this side merges again and again. */
    @Test
    fun drawingWhileThePeerMergesDoublesNothing() {
        val random = Random(1)
        val (a, b) = books(2, Ink())
        val page = a.pages().first()
        b.notes.open = true
        repeat(10) {
            a.draw(page)
            b.draw(page)
            // A stroke that clashed before is moved, and the one drawn before that erased.
            b.notes.page(page)!!.let { p -> b.put(page, p.copy(strokes = p.strokes.map { s -> stroke(s.id, s.strokeDrawn().let { it.copy(version = it.version + 1) }) })) }
            session(a, b, random)
            assertEquals(2 * (it + 1), a.notes.page(page)!!.strokes.size)
            assertEquals(a.marks().distinct().size, a.marks().size)
        }
        b.notes.open = false
        settle(listOf(a, b), random, maxRounds = 3)
        assertEquals((1..20).toList(), a.marks().sorted())
    }

    @Test
    fun strokesThatChangePagesInOppositeDirectionsAreNotLost() {
        for (drawnOn in listOf(true, false)) {
            val random = Random(1)
            val (a, b) = books(2, Ink())
            val (first, second) = a.pages()
            a.draw(first)
            a.draw(second)
            settle(listOf(a, b), random, maxRounds = 3)
            // Either device can be the one that moves them, and the other can have changed both pages.
            for ((mover, other) in listOf(a to b, b to a)) {
                val (x, y) = listOf(first, second).map { mover.notes.page(it)!!.strokes.first().id }
                mover.move(x, first, second)
                mover.move(y, second, first)
                if (drawnOn) listOf(first, second).forEach(other::draw)
                settle(listOf(a, b), random, maxRounds = 5)
            }
            assertEquals((1..if (drawnOn) 6 else 2).toList(), a.marks().sorted())
        }
    }

    @Test
    fun pagesAddedAtOnceUnderOneIdBothStay() {
        val random = Random(1)
        val (a, b) = books(2, Ink())
        val id = a.addPage()
        assertEquals(id, b.addPage())
        a.draw(id)
        b.draw(id)
        settle(listOf(a, b), random, maxRounds = 5)
        assertEquals(4, a.pages().size)
        assertEquals(listOf(1, 2), a.marks().sorted())
        assertEquals("the page of the smaller device moved", listOf(2), a.notes.page(id)!!.strokes.map { it.strokeDrawn().mark })
    }

    @Test
    fun deletingAPageKeepsWhatWasDrawnOnItElsewhere() {
        for (deleter in 0..1) {
            val random = Random(1)
            val books = books(2, Ink())
            val (first, second) = books[0].pages()
            books[deleter].deletePage(first)
            books[1 - deleter].draw(first)
            settle(books, random, maxRounds = 4)
            assertEquals(listOf(first, second), books[0].pages())
            // Without a change it goes, also when each deletes one and none would be left.
            books[0].deletePage(first)
            books[1].deletePage(second)
            settle(books, random, maxRounds = 5)
            assertEquals(1, books[0].pages().size)
            assertTrue(books[0].pages().single() !in listOf(first, second))
        }
    }
}
