// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.sync.engine

import com.lavacrafter.notes.sync.asset.AssetHashes
import com.lavacrafter.notes.sync.asset.AssetRef
import com.lavacrafter.notes.sync.asset.AssetStore
import com.lavacrafter.notes.sync.asset.AssetTransfers
import com.lavacrafter.notes.sync.asset.PartialAssets
import com.lavacrafter.notes.sync.merge.mergeSet
import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.state.InMemorySyncStateStore
import com.lavacrafter.notes.sync.state.SyncStateStore
import com.lavacrafter.notes.sync.wire.FrameCodec
import com.lavacrafter.notes.sync.wire.WireFrame
import java.io.File
import java.io.IOException
import java.io.UncheckedIOException
import java.util.TreeMap
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue

/** Object type whose content is a set of lines, merged as a set; an edit beats a deletion. */
const val SET_TYPE = "set"

/** Object type merged as an opaque value: the newer version wins. */
const val OPAQUE_TYPE = "opaque"

fun encodeSet(lines: Set<String>): ByteArray = lines.sorted().joinToString("\n").toByteArray()

fun decodeSet(bytes: ByteArray): Set<String> = String(bytes).split("\n").filter { it.isNotEmpty() }.toSet()

/** An in-memory [ObjectRepository] with the two test object types. */
class FakeRepository : ObjectRepository {
    val objects = TreeMap<ObjectKey, ByteArray>()

    /** Keys the "editor" holds open: writes and merges are deferred. */
    val busy = HashSet<ObjectKey>()
    var merges = 0

    /** The next write happens and then throws, as if the process died right after it. */
    var crashAfterNextWrite = false

    /** After this many more writes, writes fail without writing, as on a full disk; negative: never. */
    var failWritesAfter = -1

    /** Reads fail, as from a disk that went away. */
    var failReads = false

    /** Runs before each read. */
    var onRead: (ObjectKey) -> Unit = {}

    /** Runs before each write. */
    var beforeWrite: () -> Unit = {}

    override fun read(key: ObjectKey, hash: ContentHash): ByteArray? {
        onRead(key)
        if (failReads) throw UncheckedIOException(IOException("cannot read $key"))
        return objects[key]?.takeIf(hash::matches)?.copyOf()
    }

    override fun write(key: ObjectKey, expected: ContentHash?, content: ByteArray?): WriteResult {
        beforeWrite()
        if (key in busy) return WriteResult.DEFERRED
        if (objects[key]?.let(ContentHash::of) != expected) return WriteResult.STALE
        if (failWritesAfter == 0) throw UncheckedIOException(IOException("cannot write $key"))
        if (failWritesAfter > 0) failWritesAfter--
        if (content == null) objects.remove(key) else objects[key] = content.copyOf()
        if (crashAfterNextWrite) {
            crashAfterNextWrite = false
            throw SimulatedCrash("crashed after writing $key")
        }
        return WriteResult.WRITTEN
    }

    override fun merge(request: MergeRequest): MergeOutcome {
        if (request.key in busy) return MergeOutcome.Deferred
        merges++
        val local = request.local.content
        val remote = request.remote.content
        if (request.key.type == OPAQUE_TYPE) return MergeOutcome.Merged(if (request.preferLocal) local else remote)
        val ancestor = request.ancestor
        val merged = when {
            local == null && remote == null -> null
            // A deletion wins only over an unchanged object; an edit beats a deletion.
            local == null -> if (ancestor != null && ancestor.contentEquals(remote)) null else remote
            remote == null -> if (ancestor != null && ancestor.contentEquals(local)) null else local
            else -> encodeSet(mergeSet(ancestor?.let(::decodeSet).orEmpty(), decodeSet(local), decodeSet(remote)))
        }
        return MergeOutcome.Merged(merged)
    }
}

/**
 * The files of the notes of one replica, below [directory]. A line `asset:<note>/<path>` in any set object
 * of [repository] refers to one, as do [references].
 */
class FakeAssets(val directory: File, private val repository: FakeRepository) : AssetStore {
    val references = LinkedHashSet<AssetRef>()

    /** What the peer may not have. */
    val hidden = HashSet<AssetRef>()
    val hashes = AssetHashes()

    /** Every call of [file], in order. */
    val opened = ArrayList<AssetRef>()
    var beforeAdd: (AssetRef) -> Unit = {}

    val partialDirectory = File(directory, "partial")
    var partials = PartialAssets(partialDirectory, reserveBytes = 0)

    fun fileOf(ref: AssetRef) = File(directory, "notes/${ref.noteUuid}/${ref.path}")

    fun put(ref: AssetRef, content: ByteArray): File = fileOf(ref).also {
        it.parentFile.mkdirs()
        it.writeBytes(content)
    }

    fun referenced(): Set<AssetRef> = references + repository.objects.filterKeys { it.type == SET_TYPE }.values.flatMap(::decodeSet)
        .filter { it.startsWith(REFERENCE) }
        .map { line -> line.removePrefix(REFERENCE).let { AssetRef(it.substringBefore('/'), it.substringAfter('/')) } }

    override fun missing(): List<AssetRef> = referenced().filterNot { fileOf(it).exists() }

    override fun file(ref: AssetRef): File? {
        opened += ref
        return fileOf(ref).takeIf { it.isFile && ref !in hidden }
    }

    override fun add(ref: AssetRef, verified: File, hash: ContentHash): Boolean {
        beforeAdd(ref)
        val target = fileOf(ref)
        target.parentFile.mkdirs()
        if (!verified.renameTo(target)) throw IOException("cannot move ${verified.path}")
        return true
    }

    fun transfers() = AssetTransfers(this, partials, hashes)

    companion object {
        const val REFERENCE = "asset:"

        /** The line that refers to [ref]. */
        fun referenceTo(ref: AssetRef) = "$REFERENCE${ref.noteUuid}/${ref.path}"
    }
}

/** Thrown by [FakeRepository.crashAfterNextWrite]. */
class SimulatedCrash(message: String) : RuntimeException(message)

/** One replica: a repository, its sync state and its index. */
class Device(val id: String, initialState: SyncStateStore, private val clock: () -> Long) {
    constructor(id: String, instanceId: Long, indexId: Long, clock: () -> Long) :
        this(id, InMemorySyncStateStore(instanceId, indexId), clock)

    val repository = FakeRepository()

    /** Its files; null for a replica without. */
    var assets: FakeAssets? = null

    /** What each session moves files with. */
    var transfers: () -> AssetTransfers? = { assets?.transfers() }
    var state: SyncStateStore = initialState
        private set
    var index = SyncIndex(state, id, clock)
        private set

    fun put(key: ObjectKey, content: ByteArray?) {
        if (content == null) repository.objects.remove(key) else repository.objects[key] = content
        index.recordLocalChange(key, content)
    }

    fun lines(key: ObjectKey): Set<String>? = repository.objects[key]?.let(::decodeSet)

    fun editLines(key: ObjectKey, change: (Set<String>?) -> Set<String>?) {
        put(key, change(lines(key))?.let(::encodeSet))
    }

    /**
     * Replaces the sync state, as after a restore or reinstall, or the same state reopened after a
     * restart, and rescans the repository.
     */
    fun replaceState(newState: SyncStateStore, rescan: Boolean = true) {
        state = newState
        index = SyncIndex(state, id, clock)
        if (rescan) scan()
    }

    /** Brings the index up to date with the repository, as after a restart. */
    fun scan() {
        index.scan(repository.objects.mapValues { (_, v) -> ContentHash.of(v) to v.size.toLong() }) { true }
    }

    /** Rebuilds the index under a new index ID, keeping versions; what it knew of peers is lost. */
    fun rebuildIndex(newIndexId: Long) {
        val old = state
        val rebuilt = InMemorySyncStateStore(old.instanceId, newIndexId)
        for (record in old.localRecordsAfter(0)) rebuilt.putLocalRecord(record.copy(sequence = rebuilt.localSequence + 1))
        state = rebuilt
        index = SyncIndex(state, id, clock)
    }

    fun session(config: SyncConfig = SyncConfig()) = SyncSession(id, state, index, repository, config, assets = transfers())
}

/**
 * Two sessions joined by an in-memory pipe. Frames go through the real encoder and decoder and are
 * delivered in order per direction, with the two directions interleaved at random.
 */
class Link(val a: Device, val b: Device, private val random: Random, config: SyncConfig = SyncConfig()) {
    val sessionA = a.session(config)
    val sessionB = b.session(config)
    private val toA = ArrayDeque<ByteArray>()
    private val toB = ArrayDeque<ByteArray>()
    val framesToA = ArrayList<WireFrame>()
    val framesToB = ArrayList<WireFrame>()

    /** Every frame each side sent, in order. */
    val sentByA = ArrayList<WireFrame>()
    val sentByB = ArrayList<WireFrame>()

    init {
        send(sessionA.start(), toB)
        send(sessionB.start(), toA)
    }

    val finished: Boolean
        get() = sessionA.status == SyncSession.Status.FINISHED && sessionB.status == SyncSession.Status.FINISHED

    val failure: String? get() = sessionA.failure ?: sessionB.failure

    val idle: Boolean get() = toA.isEmpty() && toB.isEmpty()

    fun localChanged(device: Device) {
        if (device === a) send(sessionA.localChanged(), toB) else send(sessionB.localChanged(), toA)
    }

    /** Reports a change to the session of [device], as the app does while one runs. */
    fun report(device: Device, key: ObjectKey, content: ByteArray?, atMillis: Long) {
        val session = if (device === a) sessionA else sessionB
        val frames = session.recordLocalChange(key, content?.let(ContentHash::of), content?.size?.toLong() ?: 0, atMillis)
        send(frames, if (device === a) toB else toA)
    }

    /** Delivers one frame; false when nothing is in flight. */
    fun step(): Boolean {
        val pickA = when {
            toA.isEmpty() && toB.isEmpty() -> return false
            toA.isEmpty() -> false
            toB.isEmpty() -> true
            else -> random.nextBoolean()
        }
        deliver(pickA)
        return true
    }

    /** The next frame on its way to [device], without delivering it. */
    fun peekTo(device: Device): WireFrame? =
        (if (device === a) toA else toB).firstOrNull()?.let { FrameCodec.decodeBody(stripLength(it)) }

    /** Delivers one frame to [device]; false when none is on its way to it. */
    fun deliverTo(device: Device): Boolean {
        val toSideA = device === a
        if ((if (toSideA) toA else toB).isEmpty()) return false
        deliver(toSideA)
        return true
    }

    private fun deliver(pickA: Boolean) {
        if (pickA) {
            val frame = FrameCodec.decodeBody(stripLength(toA.removeFirst()))
            framesToA += frame
            send(sessionA.receive(frame), toB)
        } else {
            val frame = FrameCodec.decodeBody(stripLength(toB.removeFirst()))
            framesToB += frame
            send(sessionB.receive(frame), toA)
        }
    }

    /** Runs until nothing is in flight; returns the number of frames delivered. */
    fun runToEnd(limit: Int = 1_000_000): Int {
        var steps = 0
        while (step()) {
            steps++
            check(steps < limit) { "session did not settle within $limit frames" }
        }
        return steps
    }

    private fun send(frames: List<WireFrame>, queue: ArrayDeque<ByteArray>) {
        (if (queue === toB) sentByA else sentByB) += frames
        frames.forEach { queue.addLast(FrameCodec.encode(it)) }
    }

    private fun stripLength(frame: ByteArray): ByteArray {
        var i = 0
        while (frame[i].toInt() and 0x80 != 0) i++
        return frame.copyOfRange(i + 1, frame.size)
    }
}

/** A clock that moves forward by one millisecond per reading. */
class TestClock(var now: Long = 1_000_000) : () -> Long {
    override fun invoke(): Long = now++
}

/** Both replicas hold the same objects and the same version of every object. */
fun assertConverged(vararg devices: Device) {
    val first = devices.first()
    for (other in devices.drop(1)) {
        assertEquals("objects of ${first.id} and ${other.id}", first.repository.objects.keys, other.repository.objects.keys)
        for ((key, content) in first.repository.objects) {
            assertTrue("content of $key", content.contentEquals(other.repository.objects.getValue(key)))
        }
        val keys = first.state.localRecordsAfter(0).map { it.key }.toSet() + other.state.localRecordsAfter(0).map { it.key }
        for (key in keys) {
            val x = first.state.localRecord(key)
            val y = other.state.localRecord(key)
            assertNotNull("${first.id} has an entry for $key", x)
            assertNotNull("${other.id} has an entry for $key", y)
            assertTrue("same version of $key: $x vs $y", x!!.sameVersionAs(y!!))
            assertEquals("index matches repository for $key", first.repository.objects[key]?.let(ContentHash::of), x.hash)
        }
    }
}
