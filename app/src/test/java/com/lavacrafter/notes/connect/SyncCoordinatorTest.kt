// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.connect

import com.lavacrafter.notes.data.sync.PersistentSyncStateStore
import com.lavacrafter.notes.sync.engine.FakeRepository
import com.lavacrafter.notes.sync.engine.OPAQUE_TYPE
import com.lavacrafter.notes.sync.engine.ObjectRepository
import com.lavacrafter.notes.sync.engine.SET_TYPE
import com.lavacrafter.notes.sync.engine.SocketSyncStream
import com.lavacrafter.notes.sync.engine.SyncStream
import com.lavacrafter.notes.sync.engine.WriteResult
import com.lavacrafter.notes.sync.engine.decodeSet
import com.lavacrafter.notes.sync.engine.encodeSet
import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.model.ObjectRecord
import com.lavacrafter.notes.sync.state.SyncStateStore
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Coordinators joined by a network of real Unix sockets, each with its own state store on disk. The
 * control threads run by hand on a manual clock; the sessions run on real threads.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SyncCoordinatorTest {
    private val context = RuntimeEnvironment.getApplication()
    private val root: File = Files.createTempDirectory("coordinator").toFile()
    private val network = HashMap<String, App>()
    private val key = ObjectKey(SET_TYPE, "1")

    @After fun tearDown() {
        network.values.forEach { it.shutdown() }
        root.deleteRecursively()
    }

    private class FakeType(val repository: FakeRepository, override val type: String = SET_TYPE) : SyncObjectType, ObjectRepository by repository {
        var inventories = 0
        var failInventory = false
        var duringInventory: () -> Unit = {}
        val fetched = ArrayList<ObjectKey>()

        override fun read(key: ObjectKey, hash: ContentHash): ByteArray? = repository.read(key, hash).also { if (it != null) synchronized(fetched) { fetched += key } }
        override fun write(key: ObjectKey, expected: ContentHash?, content: ByteArray?): WriteResult {
            if ((content?.size ?: 0) >= noMemoryFrom) {
                ranOut++
                throw OutOfMemoryError("test")
            }
            return repository.write(key, expected, content)
        }
        var noMemoryFrom = Int.MAX_VALUE
        @Volatile var ranOut = 0

        override fun inventory(): Map<ObjectKey, Pair<ContentHash, Long>> = synchronized(repository) {
            inventories++
            duringInventory()
            if (failInventory) throw IOException("cannot read everything")
            repository.objects.mapValues { (_, content) -> ContentHash.of(content) to content.size.toLong() }
        }
    }

    private inner class App(val id: String, types: Boolean = true, newer: FakeType? = null) : SyncTransport, SyncKeepAlive {
        val control = ManualControlThread()
        val repository = FakeRepository()
        val type = FakeType(repository)
        val sessions = Executors.newSingleThreadExecutor()
        var store: PersistentSyncStateStore? = null
        var failOpen = false
        @Volatile var failRecords = false
        @Volatile var recordsFailed = false

        // The transport.
        override val state = MutableStateFlow(TransportState.IDLE)
        override var listener: SyncTransport.Listener? = null
        val known = LinkedHashMap<String, SyncDevice>()
        var held = false
        var reachable = true
        var opened = 0
        val streams = ArrayList<SocketSyncStream>()

        /** Replaces delivering the other end to the other app. */
        var deliver: (App, SyncStream) -> Boolean = { to, stream -> to.coordinator.offer(id, stream) }

        var beforeOpen: () -> Unit = {}
        var clock = 1_000_000L

        // The keep-alive service.
        var alive = false
        var mayStart = true

        val coordinator = SyncCoordinator(
            types = SyncObjectTypes(if (types) listOfNotNull(type, newer) else emptyList()),
            transport = this,
            control = control,
            sessionThread = sessions,
            keepAlive = this,
            openState = ::openState,
            maxObjectBytes = 8L shl 20,
            clock = { clock },
        )

        private fun openState(): SyncStateStore {
            if (failOpen) throw IOException("disk full")
            val opened = PersistentSyncStateStore.open(context, File(root, id), "device").also { store = it }
            return object : SyncStateStore by opened, Closeable by opened {
                override fun putLocalRecord(record: ObjectRecord) {
                    if (failRecords) {
                        recordsFailed = true
                        throw IOException("disk full")
                    }
                    opened.putLocalRecord(record)
                }
            }
        }

        init { network[id] = this }

        override fun setWanted(wanted: Boolean) {
            if (held == wanted) return
            held = wanted
            unbind?.cancel()
            unbind = null
            when {
                !wanted -> unbind = control.schedule(ConnectTransport.LINGER_MILLIS) { disconnect(TransportState.IDLE) }
                reachable && state.value != TransportState.CONNECTED -> connect()
            }
        }

        private var unbind: ControlThread.Cancellation? = null

        fun connect() {
            state.value = TransportState.CONNECTED
            control.execute { listener!!.onConnected(id, known.values.toList()) }
        }

        fun disconnect(state: TransportState) {
            this.state.value = state
            control.execute { listener!!.onUnavailable(state) }
        }

        override fun retryNow() = Unit
        override fun devices(): List<SyncDevice> = known.values.toList()

        override fun openStream(deviceId: String): SyncStream? {
            opened++
            beforeOpen()
            if (known[deviceId]?.ready != true) return null
            val (here, there) = SocketSyncStream.pair()
            streams += here
            streams += there
            if (!deliver(network.getValue(deviceId), there)) there.close()
            return here
        }

        override fun start(): Boolean = mayStart.also { if (it) alive = true }
        override fun stop() { alive = false }

        fun knows(device: SyncDevice) {
            known[device.deviceId] = device
            if (state.value == TransportState.CONNECTED) control.execute { listener!!.onDeviceChanged(device) }
        }

        fun forgets(deviceId: String) {
            known.remove(deviceId)
            control.execute { listener!!.onDeviceRemoved(deviceId) }
        }

        fun put(vararg lines: String, report: Boolean = true) {
            val content = encodeSet(lines.toSet())
            synchronized(repository) { repository.objects[key] = content }
            if (report) coordinator.localChanged(key, ContentHash.of(content), content.size.toLong())
        }

        val lines: Set<String>? get() = synchronized(repository) { repository.objects[key]?.let(::decodeSet) }

        fun <T> onSessionThread(block: () -> T): T = sessions.submit(block).get(20, TimeUnit.SECONDS)

        val peers: Set<String> get() = onSessionThread { store?.peerIds().orEmpty() }

        fun shutdown() {
            streams.forEach { it.abort() }
            sessions.shutdown()
            assertTrue("session thread ends", sessions.awaitTermination(20, TimeUnit.SECONDS))
            store?.close()
        }
    }

    /** Runs all control threads until no session runs anywhere and nothing is left to do now. */
    private fun settle() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        var quiet = 0
        while (quiet < 3) {
            check(System.nanoTime() < deadline) { "sessions do not end" }
            val before = network.values.sumOf { it.opened }
            network.values.forEach { it.control.runAll() }
            // Behind the session that runs now, if any; the wait is short, since the others may have to act first.
            val idle = network.values.all { app ->
                val marker = app.sessions.submit {}
                runCatching { marker.get(50, TimeUnit.MILLISECONDS) }.isSuccess
            }
            quiet = if (idle && network.values.sumOf { it.opened } == before) quiet + 1 else 0
        }
    }

    private fun advance(millis: Long) {
        network.values.forEach { it.control.advance(millis) }
        settle()
    }

    private fun pair(): Pair<App, App> {
        val a = App("a")
        val b = App("b")
        a.knows(device("b"))
        b.knows(device("a"))
        return a to b
    }

    @Test fun oneOpenAppIsEnoughForBothToSync() {
        val (a, b) = pair()
        a.put("from a")
        b.put("from b")
        settle()
        assertEquals("nothing happens while neither is open", 0, a.opened + b.opened)
        b.coordinator.setVisible(true)
        settle()
        assertEquals(setOf("from a", "from b"), a.lines)
        assertEquals(a.lines, b.lines)
        assertEquals("only the open app opens sessions", 0, a.opened)
        assertFalse("the served app lets go of the transport", a.held)
        assertFalse(a.alive || b.alive)
    }

    @Test fun bothOpenAtOnceConverge() {
        val (a, b) = pair()
        a.put("from a")
        b.put("from b")
        a.coordinator.setVisible(true)
        b.coordinator.setVisible(true)
        settle()
        advance(60_000)
        assertEquals(setOf("from a", "from b"), a.lines)
        assertEquals(a.lines, b.lines)
    }

    @Test fun bothStreamsOpenAtOnceLeaveTheOneOfTheSmallerDevice() {
        val (a, b) = pair()
        // Both open before either hears of the other's stream.
        val held = ArrayList<() -> Unit>()
        for (app in listOf(a, b)) app.deliver = { to, stream ->
            held += { if (!to.coordinator.offer(app.id, stream)) stream.close() }
            true
        }
        a.put("from a")
        a.coordinator.setVisible(true)
        b.coordinator.setVisible(true)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while ((a.opened == 0 || b.opened == 0) && System.nanoTime() < deadline) {
            a.control.runAll()
            b.control.runAll()
            Thread.sleep(2)
        }
        assertEquals("both opened", listOf(1, 1), listOf(a.opened, b.opened))
        held.forEach { it() }
        settle()
        assertEquals(setOf("from a"), b.lines)
        assertEquals("no further session needed", listOf(1, 1), listOf(a.opened, b.opened))
    }

    @Test fun aChangeIsSentAfterAQuietMoment() {
        val (a, b) = pair()
        a.coordinator.setVisible(true)
        settle()
        val before = a.opened
        a.put("one")
        advance(2_000)
        assertEquals(before, a.opened)
        advance(1_500)
        assertEquals(before + 1, a.opened)
        assertEquals(setOf("one"), b.lines)
    }

    @Test fun theLastChangesAreSentWhenTheAppIsLeft() {
        val (a, b) = pair()
        val c = App("c")
        a.knows(device("c"))
        c.knows(device("a"))
        a.coordinator.setVisible(true)
        settle()
        a.put("one")
        a.control.runAll()
        a.coordinator.setVisible(false)
        settle()
        assertEquals("without the quiet moment", setOf("one"), b.lines)
        assertEquals("to every device", setOf("one"), c.lines)
        // Saved by a screen that closes.
        a.put("two")
        repeat(2) { advance(4_000) }
        assertEquals(setOf("two"), b.lines)
        assertEquals(setOf("two"), c.lines)
        advance(60_000)
        val opened = a.opened
        a.put("three")
        advance(60_000)
        assertEquals("but not for long", opened, a.opened)
        assertFalse(a.held || a.alive)
    }

    @Test fun aTypeOnlyTheOtherDeviceKnowsIsNotFetched() {
        val pages = FakeType(FakeRepository(), "page")
        val page = ObjectKey("page", "1")
        pages.repository.objects[page] = byteArrayOf(1, 2, 3)
        val a = App("a", newer = pages)
        val b = App("b")
        a.knows(device("b"))
        b.knows(device("a"))
        a.put("from a")
        a.coordinator.setVisible(true)
        settle()
        assertEquals(setOf("from a"), b.lines)
        assertEquals("the content stays where it is", emptyList<ObjectKey>(), pages.fetched)
        assertTrue(a.opened <= 2)
    }

    @Test fun aStateStoreThatBrokeIsOpenedAgain() {
        val (a, b) = pair()
        a.coordinator.setVisible(true)
        settle()
        // As SQLite does with a damaged database.
        a.onSessionThread { a.store!!.close() }
        a.put("after")
        advance(4_000)
        advance(6_000)
        assertEquals(setOf("after"), b.lines)
    }

    @Test fun runningOutOfMemoryEndsOnlyTheSession() {
        val (a, b) = pair()
        a.put("from a")
        b.type.noMemoryFrom = 0
        a.coordinator.setVisible(true)
        settle()
        assertNull(b.lines)
        assertFalse(b.held)
        b.type.noMemoryFrom = Int.MAX_VALUE
        advance(6_000)
        assertEquals(setOf("from a"), b.lines)
    }

    @Test fun anObjectTooLargeForTheMemoryDoesNotStopTheOthers() {
        val large = ObjectKey(OPAQUE_TYPE, "large")
        val pages = FakeType(FakeRepository(), OPAQUE_TYPE)
        val c = App("c", newer = pages)
        val received = FakeType(FakeRepository(), OPAQUE_TYPE).also { it.noMemoryFrom = 1 shl 20 }
        val d = App("d", newer = received)
        c.knows(device("d"))
        d.knows(device("c"))
        pages.repository.objects[large] = ByteArray(6 shl 20)
        c.put("small")
        c.coordinator.setVisible(true)
        settle()
        advance(6_000)
        c.put("small", "later")
        advance(60_000)
        assertEquals(setOf("small", "later"), d.lines)
        assertNull(received.repository.objects[large])
        // The memory was needed elsewhere for a while.
        received.noMemoryFrom = Int.MAX_VALUE
        advance(SyncCoordinator.OBJECT_LIMIT_MILLIS)
        c.put("small", "last")
        advance(10_000)
        assertEquals(6 shl 20, received.repository.objects[large]?.size)
    }

    @Test fun anObjectThatNeverFitsCostsTwoSessionsNowAndThen() {
        val large = ObjectKey(OPAQUE_TYPE, "large")
        val c = App("c", newer = FakeType(FakeRepository(), OPAQUE_TYPE).also { it.repository.objects[large] = ByteArray(3 shl 19) })
        val received = FakeType(FakeRepository(), OPAQUE_TYPE).also { it.noMemoryFrom = 1 shl 20 }
        val d = App("d", newer = received)
        val e = App("e")
        c.knows(device("d"))
        d.knows(device("c"))
        d.knows(device("e"))
        e.knows(device("d"))
        c.coordinator.setVisible(true)
        settle()
        repeat(4) { advance(600_000) }
        assertEquals("8, 4 and 2 MiB", 3, received.ranOut)
        repeat(2) { round ->
            advance(SyncCoordinator.OBJECT_LIMIT_MILLIS)
            // Another device's session, without the object, proves nothing about the full limit.
            e.coordinator.setVisible(true)
            settle()
            e.coordinator.setVisible(false)
            settle()
            e.knows(device("d", ready = false))
            e.knows(device("d"))
            c.put("change $round")
            repeat(6) { advance(10_000) }
            assertEquals("8 and 2 MiB", 5 + 2 * round, received.ranOut)
            assertEquals(setOf("change $round"), d.lines)
        }
    }

    @Test fun afterAShortageOfMemoryTheFullLimitIsBackAtOnce() {
        val large = ObjectKey(OPAQUE_TYPE, "large")
        val sent = FakeType(FakeRepository(), OPAQUE_TYPE).also { it.repository.objects[large] = ByteArray(6 shl 20) }
        val c = App("c", newer = sent)
        val received = FakeType(FakeRepository(), OPAQUE_TYPE)
        val d = App("d", newer = received)
        c.knows(device("d"))
        d.knows(device("c"))
        c.put("small")
        for (type in listOf(d.type, received)) type.noMemoryFrom = 0
        c.coordinator.setVisible(true)
        settle()
        repeat(5) { advance(40_000) }
        assertTrue(d.type.ranOut + received.ranOut >= 3)
        for (type in listOf(d.type, received)) type.noMemoryFrom = Int.MAX_VALUE
        repeat(2) { advance(600_000) }
        assertNull("still left out", received.repository.objects[large])
        advance(SyncCoordinator.OBJECT_LIMIT_MILLIS)
        c.put("small", "more")
        advance(4_000)
        assertEquals(6 shl 20, received.repository.objects[large]?.size)

        // It held. The next shortage begins with half of it again, not with what the first one came to.
        advance(SyncCoordinator.OBJECT_LIMIT_MILLIS)
        c.put("small", "again")
        advance(4_000)
        received.noMemoryFrom = 0
        val other = ObjectKey(OPAQUE_TYPE, "other")
        val content = ByteArray(3 shl 20)
        synchronized(sent.repository) { sent.repository.objects[other] = content }
        c.coordinator.localChanged(other, ContentHash.of(content), content.size.toLong())
        val ranOut = received.ranOut
        advance(4_000)
        assertEquals(ranOut + 1, received.ranOut)
        received.noMemoryFrom = Int.MAX_VALUE
        advance(6_000)
        assertEquals(3 shl 20, received.repository.objects[other]?.size)
    }

    @Test fun aChangeLateInTheMinuteAfterLeavingIsSent() {
        val (a, b) = pair()
        a.coordinator.setVisible(true)
        settle()
        a.coordinator.setVisible(false)
        advance(40_000)
        a.put("late")
        advance(4_000)
        assertEquals(setOf("late"), b.lines)
        advance(SyncCoordinator.LEAVING_MILLIS)
        assertFalse(a.held)
    }

    @Test fun losingTheTransportAfterLeavingDoesNotGiveItUp() {
        val (a, b) = pair()
        a.coordinator.setVisible(true)
        settle()
        a.put("one")
        a.reachable = false
        a.disconnect(TransportState.UNREACHABLE)
        a.coordinator.setVisible(false)
        advance(5_000)
        assertTrue("so that it is tried again", a.held)
        a.reachable = true
        a.connect()
        settle()
        assertEquals(setOf("one"), b.lines)
    }

    /** a is left while a session of b has the slot, which [end] ends 15 s later. */
    private fun leftDuringASession(a: App, end: (SocketSyncStream) -> Unit = { it.close() }, change: () -> Unit) {
        val (here, there) = SocketSyncStream.pair()
        assertTrue(a.coordinator.offer("b", there))
        a.control.runAll()
        change()
        a.control.runAll()
        a.coordinator.setVisible(false)
        a.control.advance(15_000)
        end(here)
        settle()
    }

    @Test fun aSessionThatBreaksAfterTheAppWasLeftIsRetried() {
        val (a, b) = pair()
        a.coordinator.setVisible(true)
        settle()
        leftDuringASession(a) { a.put("one") }
        advance(6_000)
        assertEquals(setOf("one"), b.lines)
    }

    @Test fun aDeviceThatOnlyWaitedForItsFirstSessionGetsItAfterLeaving() {
        val (a, _) = pair()
        val c = App("c")
        c.knows(device("a"))
        a.reachable = false
        a.put("one")
        a.knows(device("c"))
        val (here, there) = SocketSyncStream.pair()
        assertTrue(a.coordinator.offer("b", there))
        a.control.runAll()
        a.coordinator.setVisible(true)
        a.connect()
        a.control.runAll()
        a.coordinator.setVisible(false)
        a.control.advance(15_000)
        assertNull(c.lines)
        here.close()
        settle()
        assertEquals(setOf("one"), c.lines)
    }

    @Test fun nothingIsOpenedLongAfterLeaving() {
        val (a, b) = pair()
        val c = App("c")
        c.knows(device("a"))
        a.knows(device("c"))
        a.coordinator.setVisible(true)
        settle()
        a.knows(device("c", ready = false))
        a.put("one")
        a.coordinator.setVisible(false)
        settle()
        advance(3_600_000)
        a.knows(device("c"))
        val opened = a.opened
        b.put("one", "from b")
        b.coordinator.setVisible(true)
        settle()
        advance(60_000)
        assertEquals(setOf("one", "from b"), a.lines)
        assertEquals(opened, a.opened)
    }

    @Test fun workThatGoesOnAfterLeavingDoesNotKeepSyncing() {
        val (a, _) = pair()
        val c = App("c")
        c.knows(device("a"))
        a.knows(device("c"))
        a.coordinator.setVisible(true)
        settle()
        a.coordinator.setVisible(false)
        val opened = a.opened
        repeat(120) {
            a.put("step $it")
            advance(1_000)
        }
        assertTrue("${a.opened - opened} sessions", a.opened - opened <= 4)
        assertFalse(a.held || a.alive)
    }

    /** A phone and a tablet that both change one object, of which the newer version wins. */
    private inner class Conflict {
        private val key = ObjectKey(OPAQUE_TYPE, "shared")
        val phoneType = FakeType(FakeRepository(), OPAQUE_TYPE)
        val tabletType = FakeType(FakeRepository(), OPAQUE_TYPE)
        val phone = App("phone", newer = phoneType)
        val tablet = App("tablet", newer = tabletType)

        init {
            phone.knows(device("tablet"))
            tablet.knows(device("phone"))
        }

        fun change(app: App, at: Long, content: String) {
            val repository = (if (app === phone) phoneType else tabletType).repository
            app.clock = at
            val bytes = content.toByteArray()
            synchronized(repository) { repository.objects[key] = bytes }
            app.coordinator.localChanged(key, ContentHash.of(bytes), bytes.size.toLong())
        }

        /** Each device's own clock during the next session. */
        fun meetAt(phoneTime: Long, tabletTime: Long) {
            phone.clock = phoneTime
            tablet.clock = tabletTime
            phone.coordinator.setVisible(true)
            settle()
            advance(6_000)
        }

        fun part() {
            phone.coordinator.setVisible(false)
            advance(SyncCoordinator.LEAVING_MILLIS)
        }

        val contents get() = listOf(phoneType, tabletType).map { synchronized(it.repository) { it.repository.objects[key]?.decodeToString() } }
    }

    @Test fun theLaterOfTwoOfflineChangesWins() = Conflict().run {
        // Once found by the first inventory, once recorded without one.
        for (round in 1..2) {
            val start = round * 10_000_000L
            part()
            change(phone, start, "early $round")
            change(tablet, start + 5_000, "late $round")
            // The phone records its change last.
            meetAt(phoneTime = start + 9_000, tabletTime = start + 8_000)
            assertEquals(List(2) { "late $round" }, contents)
        }
    }

    @Test fun aChangeDuringTheInventoryIsNotTakenForTheOneBefore() = Conflict().run {
        change(phone, 1_000_000, "early")
        change(tablet, 2_000_000, "late")
        phoneType.duringInventory = {
            phoneType.duringInventory = {}
            change(phone, 3_000_000, "latest")
        }
        meetAt(phoneTime = 3_000_000, tabletTime = 3_000_000)
        assertEquals(listOf("latest", "latest"), contents)
    }

    @Test fun aChangeKeepsItsTimeWhenRecordingItFails() = Conflict().run {
        meetAt(phoneTime = 1_000_000, tabletTime = 1_000_000)
        part()
        change(phone, 2_000_000, "early")
        change(tablet, 3_000_000, "late")
        phone.failRecords = true
        phone.clock = 4_000_000
        phone.coordinator.setVisible(true)
        advance(4_000)
        assertTrue(phone.recordsFailed)
        phone.failRecords = false
        meetAt(phoneTime = 5_000_000, tabletTime = 5_000_000)
        assertEquals(listOf("late", "late"), contents)
    }

    @Test fun afterAnErrorWhileForgettingTheRepositoriesAreComparedAgain() {
        val a = pair().first
        a.put("from a")
        a.coordinator.setVisible(true)
        settle()
        assertEquals(1, a.type.inventories)
        // As with a damaged database: closed when used, and empty when opened again.
        a.onSessionThread {
            a.store!!.close()
            File(root, "a").deleteRecursively()
        }
        a.forgets("b")
        settle()
        a.knows(device("c"))
        val c = App("c")
        c.knows(device("a"))
        settle()
        assertEquals(2, a.type.inventories)
        assertEquals(setOf("from a"), c.lines)
    }

    @Test fun whatWaitedForAnotherDevicesSessionIsSentAfterLeaving() {
        val (a, b) = pair()
        val c = App("c")
        a.knows(device("c"))
        c.knows(device("a"))
        a.coordinator.setVisible(true)
        settle()
        // b's session holds the slot: a stream on which nothing comes.
        val (here, there) = SocketSyncStream.pair()
        assertTrue(a.coordinator.offer("b", there))
        a.control.runAll()
        a.put("one")
        a.control.runAll()
        a.coordinator.setVisible(false)
        // b connects again, and that session takes longer than the app may open others.
        a.control.advance(2_000)
        val (here2, there2) = SocketSyncStream.pair()
        assertTrue(a.coordinator.offer("b", there2))
        a.control.runAll()
        a.control.advance(5_000)
        a.control.advance(15_000)
        assertNull(c.lines)
        here.close()
        here2.close()
        settle()
        assertEquals(setOf("one"), c.lines)
        assertTrue(b.opened == 0)
    }

    @Test fun anErrorWhileOpeningAStreamFreesTheSlot() {
        val (a, b) = pair()
        a.put("from a")
        a.beforeOpen = { throw OutOfMemoryError("test") }
        a.coordinator.setVisible(true)
        settle()
        assertFalse(a.alive)
        a.beforeOpen = {}
        advance(6_000)
        assertEquals(setOf("from a"), b.lines)
    }

    @Test fun whatOneDeviceSendsReachesTheThird() {
        val (a, b) = pair()
        val c = App("c")
        a.knows(device("c"))
        c.knows(device("a"))
        a.coordinator.setVisible(true)
        settle()
        advance(60_000)
        b.put("from b")
        b.coordinator.setVisible(true)
        settle()
        // One quiet moment for b's change, and one for passing it on.
        repeat(2) { advance(5_000) }
        assertEquals(setOf("from b"), a.lines)
        assertEquals(setOf("from b"), c.lines)
        val opened = a.opened + b.opened
        advance(3_600_000)
        assertEquals("and then it is quiet", opened, a.opened + b.opened)
    }

    @Test fun aBrokenStreamIsRetried() {
        val (a, b) = pair()
        a.put("from a")
        val deliver = a.deliver
        a.deliver = { _, stream -> stream.close(); true }
        a.coordinator.setVisible(true)
        settle()
        assertEquals(1, a.opened)
        assertNull(b.lines)
        a.deliver = deliver
        advance(4_000)
        assertEquals("not before the delay", 1, a.opened)
        advance(1_500)
        assertEquals(setOf("from a"), b.lines)
    }

    @Test fun afterARepositoryErrorTheIndexIsBroughtUpToDateFirst() {
        val (a, b) = pair()
        a.put("from a")
        // The object is written, but its index entry is not.
        b.repository.crashAfterNextWrite = true
        a.coordinator.setVisible(true)
        settle()
        assertEquals(1, b.type.inventories)
        advance(6_000)
        assertEquals(2, b.type.inventories)
        a.put("from a", "more")
        advance(10_000)
        assertEquals(setOf("from a", "more"), b.lines)
        assertEquals("no scan without a reason", 2, b.type.inventories)
    }

    @Test fun anIncompleteInventoryNeitherSyncsNorDeletes() {
        val (a, b) = pair()
        a.put("from a")
        a.type.failInventory = true
        a.coordinator.setVisible(true)
        settle()
        assertNull(b.lines)
        assertEquals("the other device is not left waiting", 0, a.opened)
        a.type.failInventory = false
        advance(6_000)
        assertEquals(setOf("from a"), b.lines)
    }

    @Test fun aChangeWhileIdleNeedsNoInventory() {
        val (a, b) = pair()
        a.coordinator.setVisible(true)
        settle()
        assertEquals(1, a.type.inventories)
        // Another object that cannot be read must not hold this one up.
        a.type.failInventory = true
        a.put("one")
        a.put("two")
        advance(4_000)
        assertEquals(setOf("two"), b.lines)
        a.coordinator.localChanged(key, null, 0)
        synchronized(a.repository) { a.repository.objects.remove(key) }
        advance(4_000)
        assertNull("a deletion too", b.lines)
        assertEquals(1, a.type.inventories)
    }

    @Test fun whatArrivedBeforeAnErrorStillReachesTheThird() {
        val (a, b) = pair()
        val c = App("c")
        a.knows(device("c"))
        c.knows(device("a"))
        a.coordinator.setVisible(true)
        settle()
        for (id in 1..3) {
            val other = ObjectKey(SET_TYPE, "extra $id")
            val content = encodeSet(setOf("$id"))
            synchronized(b.repository) { b.repository.objects[other] = content }
            b.coordinator.localChanged(other, ContentHash.of(content), content.size.toLong())
        }
        // The disk is full after the first; then b goes away.
        a.repository.failWritesAfter = 1
        b.coordinator.setVisible(true)
        settle()
        advance(4_000)
        a.knows(device("b", allowed = false))
        b.coordinator.setVisible(false)
        advance(4_000)
        assertEquals(1, a.repository.objects.size)
        assertEquals(a.repository.objects.keys, c.repository.objects.keys)
    }

    @Test fun stateThatCannotBeOpenedStopsSyncAndNothingElse() {
        val (a, b) = pair()
        a.put("from a")
        a.failOpen = true
        a.coordinator.setVisible(true)
        settle()
        assertNull(b.lines)
        a.failOpen = false
        advance(6_000)
        assertEquals(setOf("from a"), b.lines)
    }

    @Test fun aStreamFromADeviceThatMayNotSyncIsClosed() {
        val a = App("a")
        a.knows(device("b", allowed = false))
        for (id in listOf("b", "stranger", "a")) {
            val (here, there) = SocketSyncStream.pair()
            a.streams += here
            assertTrue(a.coordinator.offer(id, there))
            settle()
            assertFalse("closed for $id", there.isOpen)
            assertEquals(-1, here.input.read())
            here.close()
        }
        assertNull("no state was opened for them but to compare the list", a.lines)
    }

    @Test fun aStreamFasterThanTheNewsIsServed() {
        val (a, b) = pair()
        a.known["b"] = device("b", allowed = false)
        a.coordinator.setVisible(true)
        settle()
        // Allowed in Lava Connect, but the event has not arrived.
        a.known["b"] = device("b")
        b.put("from b")
        b.coordinator.setVisible(true)
        settle()
        assertEquals(setOf("from b"), a.lines)
    }

    @Test fun aStreamWaitsForTheTransportButNotForever() {
        val a = App("a")
        a.reachable = false
        val (here, there) = SocketSyncStream.pair()
        a.streams += here
        assertTrue(a.coordinator.offer("b", there))
        a.control.advance(9_000)
        assertTrue(there.isOpen)
        a.control.advance(1_500)
        assertFalse(there.isOpen)
        assertFalse(a.held)
        here.close()

        val (here2, there2) = SocketSyncStream.pair()
        a.streams += here2
        assertTrue(a.coordinator.offer("b", there2))
        a.control.runAll()
        a.disconnect(TransportState.NOT_INSTALLED)
        a.control.runAll()
        assertFalse("no use in waiting", there2.isOpen)
        here2.close()
    }

    @Test fun aRemovedDeviceIsForgottenButOneMissingFromTheListIsNot() {
        val (a, b) = pair()
        a.put("from a")
        a.coordinator.setVisible(true)
        settle()
        assertEquals(setOf("b"), a.peers)
        a.forgets("b")
        settle()
        assertEquals(emptySet<String>(), a.peers)

        // b loses its whole list, as after installing Lava Connect again.
        b.known.clear()
        b.coordinator.setVisible(true)
        settle()
        assertEquals(setOf("a"), b.peers)
        // Then another device is paired, before a is again.
        b.known["c"] = device("c", allowed = false)
        b.connect()
        settle()
        assertEquals(setOf("a"), b.peers)
    }

    @Test fun noLongerAllowedEndsTheSession() {
        val a = App("a")
        a.knows(device("b"))
        val (here, there) = SocketSyncStream.pair()
        a.streams += here
        assertTrue(a.coordinator.offer("b", there))
        a.control.runAll()
        a.control.runAll()
        assertTrue(there.isOpen)
        a.knows(device("b", allowed = false))
        settle()
        assertFalse(there.isOpen)
        assertEquals("and is not counted as a failure to retry", 0, a.opened)
        here.close()
    }

    @Test fun noSessionIsOpenedWithoutTheKeepAliveService() {
        val (a, _) = pair()
        a.mayStart = false
        a.coordinator.setVisible(true)
        settle()
        assertEquals(0, a.opened)
        a.mayStart = true
        advance(6_000)
        assertEquals(1, a.opened)
    }

    @Test fun deferredObjectsAreNotRetriedUntilTheyCanBeWritten() {
        val (a, b) = pair()
        a.put("one")
        a.coordinator.setVisible(true)
        settle()
        b.repository.busy += key
        a.put("two")
        advance(4_000)
        val opened = a.opened
        advance(3_600_000)
        assertTrue("does not spin: ${a.opened - opened}", a.opened - opened <= 12)
        assertEquals(setOf("one"), b.lines)
        b.repository.busy.clear()
        b.coordinator.setVisible(true)
        settle()
        b.coordinator.deferredObjectsReady()
        settle()
        assertEquals(setOf("two"), b.lines)
    }

    @Test fun withoutObjectTypesNothingHappens() {
        val a = App("a", types = false)
        a.knows(device("b"))
        a.coordinator.setVisible(true)
        a.coordinator.localChanged(key, null, 0)
        a.coordinator.deferredObjectsReady()
        val (here, there) = SocketSyncStream.pair()
        assertFalse(a.coordinator.offer("b", there))
        assertTrue("left to the caller", there.isOpen)
        a.control.advance(100_000)
        assertFalse(a.held)
        assertNull(a.store)
        assertFalse(File(root, "a").exists())
        here.close()
        there.close()
    }
}
