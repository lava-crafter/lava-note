// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.sync

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.model.ObjectRecord
import com.lavacrafter.notes.sync.model.VersionVector
import com.lavacrafter.notes.sync.state.Ancestor
import com.lavacrafter.notes.sync.state.PeerState
import com.lavacrafter.notes.sync.state.SyncStateStore
import com.lavacrafter.notes.sync.state.SyncStateStoreContract
import java.io.File
import java.util.UUID
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sync state store on Android's own SQLite: the :sync store contract, plus what only a device
 * shows: the synchronous level and journal mode of the connection that writes, where the files
 * really are, and a large ancestor. Each store uses its own directory under no_backup/.
 *
 *   ./gradlew deviceAcceptance -Psuite=com.lavacrafter.notes.data.sync.SyncStateStoreDeviceTest
 */
class SyncStateStoreDeviceTest : SyncStateStoreContract() {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val stores = ArrayList<PersistentSyncStateStore>()
    private val directories = ArrayList<File>()

    override fun newStore(): SyncStateStore {
        val directory = File(context.noBackupFilesDir, "sync-device-test-${UUID.randomUUID()}")
        directories += directory
        return PersistentSyncStateStore.open(context, directory, PersistentSyncStateStore.deviceFingerprint(context)).also { stores += it }
    }

    override fun storedAncestorContents(store: SyncStateStore): Int = (store as PersistentSyncStateStore).storedAncestorContents()

    @After fun tearDown() {
        stores.forEach { it.close() }
        directories.forEach { it.deleteRecursively() }
    }

    @Test
    fun theWriteConnectionCommitsDurably() {
        val store = newStore() as PersistentSyncStateStore
        val synchronous = store.writeConnectionSynchronous()
        val journal = store.writeConnectionJournalMode()
        Log.i(TAG, "write connection: synchronous=$synchronous journal_mode=$journal")
        assertEquals("synchronous=FULL on the connection that writes", 2, synchronous)
    }

    @Test
    fun everyFileIsInTheStoreDirectoryUnderNoBackup() {
        assertEquals(File(context.noBackupFilesDir, "sync"), PersistentSyncStateStore.defaultDirectory(context))
        val store = newStore() as PersistentSyncStateStore
        store.resetPeer("p", PeerState(1, 2, 0), keepAncestors = false)
        val content = "ancestor".toByteArray()
        store.transaction {
            store.putLocalRecord(record(1))
            store.putAncestor("p", ObjectKey("t", "1"), Ancestor(ContentHash.of(content), content, VersionVector.of(1L to 1L)))
        }
        val directory = store.directory
        val files = directory.walkTopDown().filter { it.isFile }.map { it.relativeTo(directory).path }.sorted().toList()
        Log.i(TAG, "files in ${directory.name}: $files")
        assertTrue(directory.canonicalPath.startsWith(context.noBackupFilesDir.canonicalPath + File.separator))
        assertTrue("state.db" in files)
        assertTrue("ancestors/${ContentHash.of(content).toHex()}" in files)
        assertFalse("nothing in databases/", context.getDatabasePath("state.db").exists())
        val databaseDirectory = context.getDatabasePath("probe").parentFile!!
        assertFalse(databaseDirectory.walkTopDown().any { it.name.startsWith("state.db") })
        assertFalse(context.filesDir.walkTopDown().any { it.name.startsWith("state.db") })
    }

    @Test
    fun aThreeMegabyteAncestorSurvivesAReopen() {
        val store = newStore() as PersistentSyncStateStore
        store.resetPeer("p", PeerState(1, 2, 0), keepAncestors = false)
        val content = Random(11).nextBytes(3 * 1024 * 1024)
        store.putAncestor("p", ObjectKey("t", "big"), Ancestor(ContentHash.of(content), content, VersionVector.of(1L to 1L)))
        val directory = store.directory
        store.close()
        stores -= store

        val reopened = PersistentSyncStateStore.open(context, directory, PersistentSyncStateStore.deviceFingerprint(context)).also { stores += it }

        assertArrayEquals(content, reopened.ancestor("p", ObjectKey("t", "big"))!!.content)
    }

    private fun record(sequence: Long) = ObjectRecord(
        key = ObjectKey("t", "$sequence"),
        version = VersionVector.of(9L to sequence),
        hash = ContentHash.of("c$sequence".toByteArray()),
        size = 2,
        sequence = sequence,
        modifiedAtMillis = sequence,
        modifiedBy = "device",
    )

    private companion object {
        const val TAG = "SyncStateStoreDeviceTest"
    }
}
