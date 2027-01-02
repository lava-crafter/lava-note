// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.engine

import com.lavacrafter.notes.sync.asset.AssetRef
import com.lavacrafter.notes.sync.asset.PartialAssets
import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.wire.AssetData
import com.lavacrafter.notes.sync.wire.AssetDataBody
import com.lavacrafter.notes.sync.wire.AssetRequest
import com.lavacrafter.notes.sync.wire.AssetRequestBody
import com.lavacrafter.notes.sync.wire.FrameCodec
import com.lavacrafter.notes.sync.wire.WireFrame
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Files fetched by a session: [a] lacks them, [b] has them, unless a test says otherwise. */
class AssetTransferTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val clock = TestClock()
    private val a = Device("device-a", 0xA1, 0xA2, clock)
    private val b = Device("device-b", 0xB1, 0xB2, clock)
    private val random = Random(11)
    private val small = SyncConfig(assetChunkBytes = 1_000, assetChunksInFlight = 3)
    private lateinit var assetsA: FakeAssets
    private lateinit var assetsB: FakeAssets

    @Before
    fun setUp() {
        assetsA = FakeAssets(folder.newFolder("a"), a.repository).also { a.assets = it }
        assetsB = FakeAssets(folder.newFolder("b"), b.repository).also { b.assets = it }
    }

    private fun named(content: ByteArray, note: String = "note") = AssetRef(note, "pdf/${ContentHash.of(content).toHex()}.pdf")

    /** A file [b] has and both refer to. */
    private fun offered(content: ByteArray, ref: AssetRef = named(content)): AssetRef {
        assetsB.put(ref, content)
        assetsA.references += ref
        return ref
    }

    private fun sync(config: SyncConfig = small): Link = Link(a, b, random, config).also {
        it.runToEnd()
        assertNull(it.failure)
        assertTrue(it.finished)
        it.close()
    }

    private fun Link.close() {
        sessionA.close()
        sessionB.close()
    }

    private fun Link.requests(): List<AssetRequest> = framesToB.mapNotNull { (it.body as? AssetRequestBody)?.assetRequest }

    private fun Link.replies(): List<AssetData> = framesToA.mapNotNull { (it.body as? AssetDataBody)?.assetData }

    private fun partialFiles(): List<File> = assetsA.partialDirectory.listFiles().orEmpty().toList()

    private fun assertArrived(ref: AssetRef, content: ByteArray) = assertArrayEquals(content, assetsA.fileOf(ref).readBytes())

    @Test
    fun filesGoBothWaysAtOnce() {
        val fromB = List(3) { random.nextBytes(10_500) }
        val fromA = random.nextBytes(8_000)
        val refs = fromB.map { offered(it) }
        assetsA.put(named(fromA), fromA)
        assetsB.references += named(fromA)

        val link = sync()

        refs.zip(fromB).forEach { (ref, content) -> assertArrived(ref, content) }
        assertArrayEquals(fromA, assetsB.fileOf(named(fromA)).readBytes())
        assertEquals(emptyList<File>(), partialFiles())
        assertEquals(emptySet<AssetRef>(), link.sessionA.missingAssets)
        assertFalse(link.sessionA.hasUnsentChanges)
        assertEquals("opened once each", refs.toSet(), assetsB.opened.toSet())
        assertEquals(refs.size, assetsB.opened.size)
        assertEquals("nothing is fetched twice", 0, sync().requests().size)
    }

    @Test
    fun filesOfTheSizeOfAPartAndOfNoneArrive() {
        val contents = listOf(0, 1, 999, 1_000, 1_001, 3_000).map { random.nextBytes(it) }
        val refs = contents.map { offered(it) }
        sync()
        refs.zip(contents).forEach { (ref, content) -> assertArrived(ref, content) }
    }

    @Test
    fun theFilesOfAPageThatJustArrivedAreFetchedInTheSameSession() {
        val first = random.nextBytes(5_000)
        val second = random.nextBytes(5_000)
        offered(first)
        val later = named(second)
        val link = Link(a, b, random, small)
        while (link.replies().size < 2) assertTrue(link.step())
        assetsB.put(later, second)
        b.editLines(ObjectKey(SET_TYPE, "page")) { setOf(FakeAssets.referenceTo(later)) }
        link.localChanged(b)
        link.runToEnd()
        assertTrue(link.finished)
        assertArrived(later, second)
    }

    @Test
    fun aLargeFileIsNeverInMemoryOrInFlightAsAWhole() {
        val size = 300L shl 20
        val source = assetsB.fileOf(AssetRef("note", "pdf/large.pdf")).also { it.parentFile.mkdirs() }
        RandomAccessFile(source, "rw").use {
            it.setLength(size)
            it.seek(size / 2)
            it.write(random.nextBytes(100_000))
        }
        val ref = AssetRef("note", "pdf/large.pdf")
        assetsA.references += ref
        val sessionA = a.session()
        val sessionB = b.session()
        val toA = ArrayDeque(sessionB.start())
        val toB = ArrayDeque(sessionA.start())
        var asked = 0
        var answered = 0
        var mostInFlight = 0
        fun send(frames: List<WireFrame>, queue: ArrayDeque<WireFrame>) {
            for (frame in frames) {
                val body = frame.body
                if (body is AssetRequestBody) asked++
                if (body is AssetDataBody) assertTrue(body.assetData.chunk.size <= 256 * 1024)
                queue += frame
            }
        }
        while (toA.isNotEmpty() || toB.isNotEmpty()) {
            // The peer answers everything before this side reads on: the most that can pile up.
            while (toB.isNotEmpty()) send(sessionB.receive(toB.removeFirst()), toA)
            mostInFlight = maxOf(mostInFlight, asked - answered)
            toA.removeFirstOrNull()?.let { frame ->
                if (frame.body is AssetDataBody) answered++
                send(sessionA.receive(frame), toB)
            }
        }
        assertEquals(SyncSession.Status.FINISHED, sessionA.status)
        assertEquals(8, mostInFlight)
        assertEquals(size, assetsA.fileOf(ref).length())
        assertEquals(source.inputStream().use(ContentHash::of), assetsA.fileOf(ref).inputStream().use(ContentHash::of))
    }

    @Test
    fun aBrokenTransferGoesOnWhereItStopped() {
        for (legacyName in listOf(false, true)) for (parts in 1..7) {
            val content = random.nextBytes(7_500)
            val ref = offered(content, if (legacyName) AssetRef("note", "pdf/My notes $parts.pdf") else named(content))
            val first = Link(a, b, random, small)
            while (first.replies().size < parts) assertTrue(first.step())
            first.close()
            assertEquals(listOf(ref), first.sessionA.missingAssets.toList())
            assertEquals(parts * 1_000L, partialFiles().single().length())
            // As a new process has it.
            assetsA.partials = PartialAssets(assetsA.partialDirectory, 0)

            val second = sync()

            assertArrived(ref, content)
            assertEquals(parts * 1_000L, second.requests().first().offset)
            assertEquals(content.size - parts * 1_000, second.replies().sumOf { it.chunk.size })
        }
    }

    /** A session that breaks after [parts] replies. */
    private fun breakAfter(parts: Int) {
        val link = Link(a, b, random, small)
        while (link.replies().size < parts) assertTrue(link.step())
        link.close()
    }

    @Test
    fun aFileWithoutAHashInItsNameThatThePeerNowHasOtherwiseIsFetchedFromItsStart() {
        val old = random.nextBytes(7_500)
        val ref = offered(old, AssetRef("note", "pdf/My notes.pdf"))
        breakAfter(3)
        val content = random.nextBytes(6_500)
        assetsB.put(ref, content)

        val link = sync()

        assertArrived(ref, content)
        assertEquals(emptySet<AssetRef>(), link.sessionA.missingAssets)
        assertEquals(1, link.replies().count { it.unavailable })
        assertEquals("another peer may have it", 3_000L, partialFiles().single().length())
    }

    @Test
    fun aFileWithoutAHashInItsNameThatThePeerDoesNotHaveIsAskedForOnceMore() {
        val ref = offered(random.nextBytes(7_500), AssetRef("note", "pdf/My notes.pdf"))
        breakAfter(3)
        assetsB.fileOf(ref).delete()
        val link = sync()
        assertEquals(setOf(ref), link.sessionA.missingAssets)
        assertEquals(2, link.requests().size)
        assertEquals(3_000L, partialFiles().single().length())
    }

    /** The peer could not read the file for the first request only. */
    @Test
    fun aFileFetchedFromItsStartDoesNotGoBehindWhatWasThere() {
        val content = random.nextBytes(7_500)
        val ref = offered(content, AssetRef("note", "pdf/My notes.pdf"))
        breakAfter(3)
        var first = true
        val session = syncChanging { data -> if (first) AssetData(data.requestId, unavailable = true).also { first = false } else data }
        assertEquals(emptySet<AssetRef>(), session.missingAssets)
        assertArrived(ref, content)
        assertEquals(emptyList<File>(), partialFiles())
    }

    @Test
    fun aSessionLeavesNoMoreThanTheNewestParts() {
        repeat(6) { offered(random.nextBytes(2_500)) }
        assetsA.beforeAdd = {
            assertTrue("${partialFiles()}", partialFiles().size <= PartialAssets.KEEP_FILES + 1)
            throw IOException("no")
        }
        assertEquals(6, sync().sessionA.missingAssets.size)
        assertEquals(PartialAssets.KEEP_FILES, partialFiles().size)
    }

    @Test
    fun aCompleteFileThatCouldNotBeMovedIsNotFetchedAgain() {
        val content = random.nextBytes(2_500)
        val ref = offered(content)
        assetsA.beforeAdd = { throw IOException("no") }
        assertEquals(setOf(ref), sync().sessionA.missingAssets)
        assetsA.beforeAdd = {}
        assertEquals(0, sync().replies().sumOf { it.chunk.size })
        assertArrived(ref, content)
    }

    @Test
    fun aDamagedBeginningIsFetchedAgainOnce() {
        val content = random.nextBytes(7_500)
        for (damage in listOf<(File) -> Unit>(
            { file -> file.writeBytes(file.readBytes().also { it[10] = (it[10] + 1).toByte() }) },
            { file -> file.appendBytes(ByteArray(10_000)) },
        )) {
            val ref = offered(content)
            val first = Link(a, b, random, small)
            while (first.replies().size < 3) assertTrue(first.step())
            first.close()
            damage(partialFiles().single())

            val second = sync()

            assertArrived(ref, content)
            assertEquals(1, second.requests().count { it.offset == 0L })
            assertEquals(emptyList<File>(), partialFiles())
            assetsA.fileOf(ref).delete()
        }
    }

    /** Runs a session with every reply to [a] passed through [change]. */
    private fun syncChanging(change: (AssetData) -> AssetData): SyncSession {
        val sessionA = a.session(small)
        val sessionB = b.session(small)
        val toA = ArrayDeque(sessionB.start())
        val toB = ArrayDeque(sessionA.start())
        while (toA.isNotEmpty() || toB.isNotEmpty()) {
            toB.removeFirstOrNull()?.let { toA += sessionB.receive(it) }
            toA.removeFirstOrNull()?.let { frame ->
                val body = frame.body
                toB += sessionA.receive(if (body is AssetDataBody) WireFrame(AssetDataBody(change(body.assetData))) else frame)
            }
        }
        sessionA.close()
        sessionB.close()
        return sessionA
    }

    private fun AssetData.with(
        requestId: Long = this.requestId,
        hash: ByteArray = this.hash,
        totalSize: Long = this.totalSize,
        offset: Long = this.offset,
        chunk: ByteArray = this.chunk,
    ) = AssetData(requestId, unavailable, hash, totalSize, offset, chunk)

    @Test
    fun contentThatIsNotWhatItsHashSaysNeverReachesTheNote() {
        val good = random.nextBytes(2_000)
        val bad = offered(random.nextBytes(4_500))
        offered(good)
        val session = syncChanging { data ->
            if (data.totalSize == 4_500L && data.offset == 2_000L) data.with(chunk = data.chunk.reversedArray()) else data
        }
        assertEquals(SyncSession.Status.FINISHED, session.status)
        assertEquals(setOf(bad), session.missingAssets)
        assertFalse("another session would not help", session.hasUnsentChanges)
        assertFalse(assetsA.fileOf(bad).exists())
        assertEquals(emptyList<File>(), partialFiles())
        assertArrived(named(good), good)
    }

    @Test
    fun repliesThatDoNotMatchTheirRequestsAreProtocolErrors() {
        val ref = offered(random.nextBytes(4_500), AssetRef("note", "pdf/old.pdf"))
        val other = ByteArray(32) { 1 }
        val changes = listOf<(AssetData) -> AssetData>(
            { if (it.offset == 2_000L) it.with(totalSize = 4_600) else it },
            { if (it.offset == 2_000L) it.with(hash = other) else it },
            { if (it.offset == 2_000L) it.with(offset = 3_000) else it },
            { if (it.offset == 2_000L) it.with(requestId = it.requestId + 1) else it },
            { if (it.offset == 2_000L) it.with(chunk = it.chunk + 1) else it },
            { if (it.offset == 2_000L) it.with(chunk = it.chunk.copyOf(999)) else it },
            { it.with(totalSize = -1, chunk = ByteArray(0)) },
            { it.with(hash = ByteArray(5)) },
        )
        changes.forEachIndexed { i, change ->
            assertEquals("change $i", SyncSession.Status.FAILED, syncChanging(change).status)
            assertFalse(assetsA.fileOf(ref).exists())
            partialFiles().forEach(File::delete)
        }
        // The hash in the name is known from the first request on.
        offered(random.nextBytes(500))
        assetsA.references -= ref
        assertEquals(SyncSession.Status.FAILED, syncChanging { it.with(hash = other) }.status)
    }

    @Test
    fun objectsAreNotHeldUpByALargeFile() {
        val ref = offered(random.nextBytes(100_000))
        val key = ObjectKey(SET_TYPE, "page")
        val link = Link(a, b, random, small)
        while (link.replies().size < 5) assertTrue(link.step())
        b.editLines(key) { setOf("line") }
        link.localChanged(b)
        while (a.lines(key) == null) assertTrue(link.step())
        assertTrue("after ${link.replies().size} parts", link.replies().size < 40)
        assertFalse(assetsA.fileOf(ref).exists())
        link.runToEnd()
        assertTrue(link.finished)
        assertTrue(assetsA.fileOf(ref).exists())
        assertConverged(a, b)
    }

    @Test
    fun whatThePeerDoesNotGiveIsLeftOut() {
        val absent = AssetRef("note", "pdf/absent.pdf")
        assetsA.references += absent
        val hidden = offered(random.nextBytes(100)).also { assetsB.hidden += it }
        val damaged = named(random.nextBytes(3_000))
        offered(random.nextBytes(3_000), damaged)
        val content = random.nextBytes(3_000)
        val there = offered(content)

        val link = sync()

        assertEquals(setOf(absent, hidden, damaged), link.sessionA.missingAssets)
        assertFalse(link.sessionA.outOfSpace)
        assertFalse(link.sessionA.hasUnsentChanges)
        assertArrived(there, content)
        val refused = link.replies().filter { it.unavailable }
        assertEquals(3, refused.size)
        // Which of the reasons it was cannot be told.
        for (reply in refused) assertEquals(AssetData(reply.requestId, unavailable = true), reply)
    }

    @Test
    fun aFileThatVanishesFromThePeerWhileItIsSentStillArrives() {
        val content = random.nextBytes(20_000)
        val ref = offered(content)
        val link = Link(a, b, random, small)
        while (link.replies().size < 3) assertTrue(link.step())
        assertTrue(assetsB.fileOf(ref).delete())
        link.runToEnd()
        assertArrived(ref, content)
    }

    @Test
    fun aFileThatBecomesShorterWhileItIsSentIsLeftOut() {
        val ref = offered(random.nextBytes(20_000))
        val link = Link(a, b, random, small)
        while (link.replies().size < 3) assertTrue(link.step())
        RandomAccessFile(assetsB.fileOf(ref), "rw").use { it.setLength(4_000) }
        link.runToEnd()
        assertTrue(link.finished)
        assertEquals(setOf(ref), link.sessionA.missingAssets)
    }

    @Test
    fun aFileWithoutAHashInItsNameIsAskedForWithTheHashOfTheFirstReply() {
        val content = random.nextBytes(4_500)
        offered(content, AssetRef("note", "pdf/My notes.pdf"))
        val requests = sync().requests()
        assertEquals(5, requests.size)
        assertEquals(0, requests.first().hash.size)
        for (request in requests.drop(1)) assertArrayEquals(ContentHash.of(content).toByteArray(), request.hash)
    }

    @Test
    fun aFullDiskLeavesTheFileOutAndNotTheSession() {
        offered(random.nextBytes(5_000))
        assetsA.partials = PartialAssets(assetsA.partialDirectory, reserveBytes = Long.MAX_VALUE / 2)
        b.editLines(ObjectKey(SET_TYPE, "page")) { setOf("line") }
        val link = sync()
        assertTrue(link.sessionA.outOfSpace)
        assertEquals(1, link.sessionA.missingAssets.size)
        assertEquals("only the first part was sent", 1, link.replies().size)
        assertConverged(a, b)
    }

    @Test
    fun aFileThatCannotBeWrittenLeavesTheOthersAlone() {
        val content = random.nextBytes(5_000)
        val unwritable = offered(content)
        val other = offered(random.nextBytes(4_000))
        val interrupted = Link(a, b, random, small)
        while (interrupted.replies().isEmpty()) assertTrue(interrupted.step())
        interrupted.close()
        assertTrue(partialFiles().single().setReadOnly())

        val link = sync()

        assertEquals(setOf(unwritable), link.sessionA.missingAssets)
        assertFalse(link.sessionA.outOfSpace)
        assertTrue(assetsA.fileOf(other).exists())
        assertEquals("its space is given back", emptyList<File>(), partialFiles())
        sync()
        assertArrived(unwritable, content)
    }

    @Test
    fun oldPartsAreRemoved() {
        val now = 100L * 24 * 60 * 60_000
        val day = 24 * 60 * 60_000L
        val directory = assetsA.partialDirectory.also { it.mkdirs() }
        fun part(name: String, age: Long) = File(directory, "$name.part").also {
            it.writeText(name)
            assertTrue(it.setLastModified(now - age))
        }
        val partials = PartialAssets(directory, 0) { now }
        part("old", 8 * day)
        part("recent", 6 * day)
        partials.prune()
        assertEquals(setOf("recent.part"), directory.list()!!.toSet())
        for (i in 1..4) part("p$i", i * day)
        partials.prune()
        assertEquals(setOf("p1.part", "p2.part", "p3.part"), directory.list()!!.toSet())
    }

    /** [stream] with an output that takes [millis] for every write. */
    private fun slow(stream: SyncStream, millis: Long): SyncStream = object : SyncStream by stream {
        override val output = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) {
                Thread.sleep(millis)
                stream.output.write(b, off, len)
            }
        }
    }

    @Test
    fun aTransferMayTakeMuchLongerThanTheIdleTimeout() {
        val content = random.nextBytes(20_000)
        val ref = offered(content)
        val (streamA, streamB) = SocketSyncStream.pair()
        val pool = Executors.newFixedThreadPool(2)
        try {
            val started = System.nanoTime()
            val resultA = pool.submit(Callable { StreamSyncRunner(a.session(small), streamA, 600).run() })
            val resultB = pool.submit(Callable { StreamSyncRunner(b.session(small), slow(streamB, 100), 600).run() })
            assertNull(resultA.get(30, TimeUnit.SECONDS).failure)
            assertTrue(resultB.get(30, TimeUnit.SECONDS).finished)
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) > 1_000)
            assertArrived(ref, content)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun aPeerThatFallsSilentDuringATransferFailsTheSessionAndClosesTheFiles() {
        val ref = offered(random.nextBytes(20_000))
        val (stream, peer) = SocketSyncStream.pair()
        val pool = Executors.newSingleThreadExecutor()
        try {
            val result = pool.submit(Callable { StreamSyncRunner(a.session(small), stream, 500).run() })
            val session = b.session(small)
            val frames = ArrayDeque(session.start())
            var parts = 0
            while (parts < 4) {
                while (frames.isNotEmpty() && parts < 4) {
                    val frame = frames.removeFirst()
                    if (frame.body is AssetDataBody) parts++
                    peer.output.write(FrameCodec.encode(frame))
                }
                if (parts < 4) frames += session.receive(FrameCodec.read(peer.input)!!)
            }
            val ended = result.get(10, TimeUnit.SECONDS)
            assertFalse(ended.finished)
            assertTrue(ended.failure, "no frame from the peer" in ended.failure!!)
            assertEquals(setOf(ref), ended.missingAssets)
            assertEquals(4_000L, partialFiles().single().length())
            val open = File("/proc/self/fd").listFiles().orEmpty().map { it.canonicalPath }
            assertEquals(emptyList<String>(), open.filter { it.startsWith(assetsA.directory.canonicalPath) })
            session.close()
        } finally {
            pool.shutdownNow()
            peer.close()
        }
    }
}
