// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.sync

import android.os.Process
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.model.ObjectRecord
import com.lavacrafter.notes.sync.model.VersionVector
import com.lavacrafter.notes.sync.state.Ancestor
import com.lavacrafter.notes.sync.state.PeerState
import java.io.File
import java.util.Properties
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The sync state across a process killed in the middle of a transaction. The two halves run in
 * separate processes:
 *
 *   ./gradlew deviceAcceptance -Psuite=sync-state-restart
 *
 * [prepare] commits local entries, a peer's entries and an ancestor in the real location
 * (no_backup/sync/), then starts one more transaction on another thread that writes more of each,
 * including a new ancestor file, and never ends. The test returns with that transaction open, and
 * the process is stopped. [assertAfterRestart], in a new process: everything committed is there
 * with the same identity, nothing of the open transaction is, and its ancestor file is gone.
 */
class SyncStateRestartDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixture get() = File(context.noBackupFilesDir, "sync-state-restart.properties")
    private val peerKey = ObjectKey("t", "peer")
    private val ancestorKey = ObjectKey("t", "ancestor")

    @Test fun prepare() {
        check(!fixture.exists()) { "Clean up the previous sync state restart fixture before preparing again" }
        val directory = PersistentSyncStateStore.defaultDirectory(context)
        directory.deleteRecursively()
        val store = PersistentSyncStateStore.open(context)
        val committedAncestor = "committed ancestor".toByteArray()
        for (sequence in 1..COMMITTED) store.putLocalRecord(record(sequence))
        store.transaction {
            store.resetPeer(PEER, PeerState(7, 8, 0), keepAncestors = false)
            store.putPeerRecords(PEER, listOf(record(3).copy(key = peerKey)))
            store.putAncestor(PEER, ancestorKey, Ancestor(ContentHash.of(committedAncestor), committedAncestor, VersionVector.of(1L to 1L)))
        }
        val uncommittedAncestor = ByteArray(256 * 1024) { (it % 251).toByte() }
        val uncommittedFile = File(File(directory, "ancestors"), ContentHash.of(uncommittedAncestor).toHex())
        val properties = Properties().apply {
            setProperty("instanceId", store.instanceId.toString())
            setProperty("indexId", store.indexId.toString())
            setProperty("pid", Process.myPid().toString())
            setProperty("committedAncestor", ContentHash.of(committedAncestor).toHex())
            setProperty("uncommittedAncestor", uncommittedFile.name)
        }

        val written = CountDownLatch(1)
        Thread({
            store.transaction {
                // Enough rows that SQLite has to put some of them in the journal or WAL before the commit.
                for (sequence in COMMITTED + 1..COMMITTED + UNCOMMITTED) store.putLocalRecord(record(sequence))
                store.putPeerRecords(PEER, listOf(record(9).copy(key = ObjectKey("t", "peer-uncommitted"))))
                store.putAncestor(PEER, ancestorKey, Ancestor(ContentHash.of(uncommittedAncestor), uncommittedAncestor, VersionVector.of(1L to 1L)))
                written.countDown()
                // Hold the transaction open until the process is stopped.
                Thread.sleep(Long.MAX_VALUE)
            }
        }, "sync-state-open-transaction").apply { isDaemon = true }.start()
        assertTrue("the open transaction wrote its rows", written.await(60, TimeUnit.SECONDS))
        assertTrue("the uncommitted ancestor file is on disk", uncommittedFile.isFile)
        val files = directory.walkTopDown().filter { it.isFile }.map { "${it.relativeTo(directory).path} ${it.length()}" }.toList()
        Log.i(TAG, "prepared with a transaction open; files: $files")
        fixture.outputStream().use { properties.store(it, null) }
    }

    @Test fun assertAfterRestart() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syncStateRestartAssert") == "true")
        val properties = Properties().apply { fixture.inputStream().use { load(it) } }
        val directory = PersistentSyncStateStore.defaultDirectory(context)
        val store = PersistentSyncStateStore.open(context)
        try {
            assertNotEquals("The assert half must run in a new process", properties.getProperty("pid").toInt(), Process.myPid())
            assertEquals("same instance after a restart", properties.getProperty("instanceId").toLong(), store.instanceId)
            assertEquals(properties.getProperty("indexId").toLong(), store.indexId)
            assertEquals(COMMITTED, store.localSequence)
            assertEquals((1..COMMITTED).map(::record), store.localRecordsAfter(0))
            assertEquals(PeerState(7, 8, 3), store.peer(PEER))
            assertEquals(listOf(peerKey), store.peerRecords(PEER).map { it.key })
            assertEquals("committed ancestor", String(store.ancestor(PEER, ancestorKey)!!.content!!))
            val ancestors = File(directory, "ancestors")
            assertFalse("the uncommitted ancestor file was removed", File(ancestors, properties.getProperty("uncommittedAncestor")).exists())
            assertEquals(setOf(properties.getProperty("committedAncestor")), ancestors.list()!!.toSet())
            assertEquals(2, store.writeConnectionSynchronous())
            Log.i(TAG, "after restart: sequence ${store.localSequence}, journal_mode=${store.writeConnectionJournalMode()}")
        } finally {
            store.close()
            directory.deleteRecursively()
            check(fixture.delete())
        }
    }

    private fun record(sequence: Long) = ObjectRecord(
        key = ObjectKey("t", "$sequence"),
        version = VersionVector.of(0x51L to sequence),
        hash = ContentHash.of("content $sequence".toByteArray()),
        size = "content $sequence".length.toLong(),
        sequence = sequence,
        modifiedAtMillis = 1_000 + sequence,
        modifiedBy = "this device",
    )

    private companion object {
        const val TAG = "SyncStateRestartDeviceTest"
        const val PEER = "peer-device"
        const val COMMITTED = 50L
        const val UNCOMMITTED = 2_000L
    }
}
