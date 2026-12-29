// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.connect

import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.system.Os
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.data.DEFAULT_NOTE_BRANCH_ID
import com.lavacrafter.notes.data.NoteContentFileStore
import com.lavacrafter.notes.data.NoteContentRepository
import com.lavacrafter.notes.data.NotePageKind
import com.lavacrafter.notes.data.PageBackgroundData
import com.lavacrafter.notes.data.PageBackgroundKind
import com.lavacrafter.notes.data.sync.AssetScope
import com.lavacrafter.notes.data.sync.NoteAssetStore
import com.lavacrafter.notes.manager.StrokeManager
import com.lavacrafter.notes.sync.asset.AssetHashes
import com.lavacrafter.notes.sync.asset.AssetRef
import com.lavacrafter.notes.sync.asset.AssetTransfers
import com.lavacrafter.notes.sync.asset.PartialAssets
import com.lavacrafter.notes.sync.engine.Device
import com.lavacrafter.notes.sync.engine.SET_TYPE
import com.lavacrafter.notes.sync.engine.StreamSyncRunner
import com.lavacrafter.notes.sync.engine.SyncResult
import com.lavacrafter.notes.sync.engine.SyncStream
import com.lavacrafter.notes.sync.engine.TestClock
import com.lavacrafter.notes.sync.engine.assertConverged
import com.lavacrafter.notes.sync.engine.encodeSet
import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Sessions over the descriptors Android really hands out: a socket pair, passed through a Parcel as
 * Lava Connect does. Host tests cannot show how these behave when they are shut down and closed.
 *
 *   ./gradlew deviceAcceptance -Psuite=com.lavacrafter.notes.connect.SyncChannelDeviceTest
 */
class SyncChannelDeviceTest {
    private val threads = Executors.newCachedThreadPool()

    @After fun tearDown() {
        threads.shutdownNow()
    }

    private fun pair(): Pair<SyncChannel, SyncChannel> {
        val (one, two) = ParcelFileDescriptor.createSocketPair()
        return SyncChannel(one.throughParcel()) to SyncChannel(two.throughParcel())
    }

    private fun ParcelFileDescriptor.throughParcel(): ParcelFileDescriptor {
        val parcel = Parcel.obtain()
        try {
            parcel.writeFileDescriptor(fileDescriptor)
            parcel.setDataPosition(0)
            return parcel.readFileDescriptor()
        } finally {
            parcel.recycle()
            close()
        }
    }

    private fun <T> start(block: () -> T) = threads.submit(Callable(block))

    private fun sync(a: Device, b: Device): Pair<SyncResult, SyncResult> {
        val (streamA, streamB) = pair()
        val resultB = start { StreamSyncRunner(b.session(), streamB).run() }
        val resultA = StreamSyncRunner(a.session(), streamA).run()
        return resultA to resultB.get(30, TimeUnit.SECONDS)
    }

    @Test fun sessionsEndCleanlyAndLeaveNoDescriptors() {
        val clock = TestClock()
        val a = Device("a", 1, 11, clock)
        val b = Device("b", 2, 22, clock)
        // Larger than the buffers of a socket, so that both sides block on writing.
        a.put(ObjectKey(SET_TYPE, "large"), encodeSet((0 until 60_000).map { "line $it" }.toSet()))
        b.put(ObjectKey(SET_TYPE, "other"), encodeSet((0 until 60_000).map { "other $it" }.toSet()))
        fun session(round: Int) {
            a.put(ObjectKey(SET_TYPE, "round"), encodeSet(setOf("$round")))
            for (result in sync(a, b).toList()) assertTrue("round $round: ${result.failure}", result.finished)
        }
        // Classes, threads and streams of the first rounds stay.
        repeat(5) { session(it) }
        val before = openDescriptors()
        val startedAt = System.nanoTime()
        repeat(100) { session(5 + it) }
        val after = openDescriptors()
        Log.i("SyncChannelDeviceTest", "100 sessions in ${(System.nanoTime() - startedAt) / 1_000_000} ms, descriptors $before -> $after")
        assertConverged(a, b)
        assertTrue("descriptors: $before before, $after after", after <= before + 5)
    }

    @Test fun theOutputEndsWhileTheInputStaysOpen() {
        val (one, two) = pair()
        one.output.write(byteArrayOf(1, 2, 3))
        one.finishOutput()
        assertEquals(listOf(1, 2, 3, -1), List(4) { two.input.read() })
        two.output.write(4)
        two.finishOutput()
        assertEquals(listOf(4, -1), List(2) { one.input.read() })
        one.close()
        two.close()
    }

    @Test fun abortWakesABlockedReaderAndWriter() {
        val (one, two) = pair()
        val reader = start { runCatching { one.input.read() }.getOrDefault(-1) }
        val writer = start { runCatching { while (true) one.output.write(ByteArray(64 * 1024)) }.isFailure }
        Thread.sleep(300)
        assertTrue("both block", !reader.isDone && !writer.isDone)
        one.abort()
        assertEquals(-1, reader.get(5, TimeUnit.SECONDS))
        assertTrue(writer.get(5, TimeUnit.SECONDS))
        one.close()
        // Nothing left to reach.
        one.abort()
        one.close()
        two.close()
    }

    private class Counting(private val stream: SyncStream) : SyncStream by stream {
        val received = AtomicLong()
        override val input: InputStream = object : InputStream() {
            override fun read(): Int = stream.input.read().also { if (it >= 0) received.incrementAndGet() }
            override fun read(b: ByteArray, off: Int, len: Int): Int = stream.input.read(b, off, len).also { if (it > 0) received.addAndGet(it.toLong()) }
        }
    }

    private class OneNote(private val id: Long, private val uuid: String) : AssetScope {
        override suspend fun noteUuids() = listOf(uuid)
        override suspend fun noteId(noteUuid: String) = id.takeIf { noteUuid == uuid }
    }

    /**
     * A PDF of [LARGE_BYTES] between two notes that stand for one note on two devices. The connection breaks
     * on the way and the next session goes on from there. Needs about 700 MB of free space.
     */
    @Test fun aLargePdfArrivesAcrossABrokenConnection() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fileStore = NoteContentFileStore(context)
        val repository = NoteContentRepository(context, StrokeManager())
        val uuid = UUID.randomUUID().toString()
        val (here, there) = List(2) { Random.nextLong(1L shl 40, Long.MAX_VALUE) }
        val partials = NoteAssetStore.partialsDirectory(context.noBackupFilesDir)
        val sampling = AtomicBoolean(true)
        try {
            val source = File(fileStore.ensurePdfAssetsDir(there), "My notes.pdf")
            val block = Random(1).nextBytes(1 shl 20)
            source.outputStream().use { out ->
                repeat((LARGE_BYTES / block.size).toInt()) { i ->
                    block[0] = i.toByte()
                    out.write(block)
                }
            }
            val expected = source.inputStream().use(ContentHash::of)
            val path = "pdf/${expected.toHex()}.pdf"
            assertTrue(source.renameTo(File(fileStore.noteDir(there), path)))
            val target = File(fileStore.noteDir(here), path)
            runBlocking {
                val page = repository.loadPageContents(here).first()
                val background = PageBackgroundData(PageBackgroundKind.PDF_PAGE, assetPath = path, pdfSourcePageIndex = 0)
                repository.savePageContents(here, DEFAULT_NOTE_BRANCH_ID, listOf(page.copy(pageKind = NotePageKind.PDF, background = background)))
            }
            val clock = TestClock()
            val a = Device("a", 1, 11, clock)
            val b = Device("b", 2, 22, clock)
            val hashes = AssetHashes()
            a.transfers = { AssetTransfers(NoteAssetStore(repository.noteAssets, OneNote(here, uuid)), PartialAssets(partials), AssetHashes()) }
            b.transfers = { AssetTransfers(NoteAssetStore(repository.noteAssets, OneNote(there, uuid)), PartialAssets(File(partials, "unused")), hashes) }

            Runtime.getRuntime().gc()
            val heapBefore = usedHeap()
            val heapPeak = AtomicLong(heapBefore)
            val sampler = start {
                while (sampling.get()) {
                    heapPeak.accumulateAndGet(usedHeap(), ::maxOf)
                    Thread.sleep(20)
                }
            }
            /** Runs a session, broken once [breakAt] bytes have come; returns the result and the bytes that came. */
            fun session(breakAt: Long): Triple<SyncResult, Long, Long> {
                val (streamA, streamB) = pair()
                val counting = Counting(streamA)
                val startedAt = System.nanoTime()
                val resultA = start { StreamSyncRunner(a.session(), counting).run() }
                val resultB = start { StreamSyncRunner(b.session(), streamB).run() }
                while (!resultA.isDone && counting.received.get() < breakAt) Thread.sleep(5)
                if (!resultA.isDone) streamA.abort()
                val result = resultA.get(90, TimeUnit.SECONDS)
                resultB.get(90, TimeUnit.SECONDS)
                return Triple(result, counting.received.get(), (System.nanoTime() - startedAt) / 1_000_000)
            }

            val (broken, _, brokenMillis) = session(LARGE_BYTES * 2 / 5)
            assertFalse(broken.finished)
            assertEquals(setOf(AssetRef(uuid, path)), broken.missingAssets)
            val partial = partials.listFiles()!!.single { it.isFile }
            val kept = partial.length()
            val inode = Os.stat(partial.path).st_ino
            assertTrue("$kept bytes kept", kept in LARGE_BYTES / 4..LARGE_BYTES * 3 / 4)
            assertFalse(target.exists())

            val (resumed, received, resumedMillis) = session(Long.MAX_VALUE)
            sampling.set(false)
            sampler.get(5, TimeUnit.SECONDS)
            val heapGrowth = heapPeak.get() - heapBefore
            Log.i(
                "SyncChannelDeviceTest",
                "asset of ${LARGE_BYTES shr 20} MB: broken after $brokenMillis ms with ${kept shr 20} MB, " +
                    "resumed ${received shr 20} MB in $resumedMillis ms, heap +${heapGrowth shr 20} MB",
            )
            assertTrue("${resumed.failure}", resumed.finished)
            assertEquals(emptySet<AssetRef>(), resumed.missingAssets)
            assertEquals(expected, target.inputStream().use(ContentHash::of))
            assertEquals("moved, not copied", inode, Os.stat(target.path).st_ino)
            assertTrue("$received bytes for the rest of $kept", received in LARGE_BYTES - kept..LARGE_BYTES - kept + (1 shl 20))
            // Both sides run here, and what they leave for the garbage collector counts too.
            assertTrue("heap grew by $heapGrowth", heapGrowth < LARGE_BYTES / 2)
        } finally {
            sampling.set(false)
            fileStore.deleteNoteFiles(here)
            fileStore.deleteNoteFiles(there)
            partials.deleteRecursively()
        }
    }

    private fun usedHeap(): Long = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }

    private fun openDescriptors(): Int = File("/proc/self/fd").list()!!.size

    private companion object {
        const val LARGE_BYTES = 200L shl 20
    }
}
