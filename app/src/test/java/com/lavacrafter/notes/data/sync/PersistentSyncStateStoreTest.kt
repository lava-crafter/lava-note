// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.sync

import android.database.sqlite.SQLiteCantOpenDatabaseException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import com.lavacrafter.notes.sync.engine.Device
import com.lavacrafter.notes.sync.engine.Link
import com.lavacrafter.notes.sync.engine.OPAQUE_TYPE
import com.lavacrafter.notes.sync.engine.SET_TYPE
import com.lavacrafter.notes.sync.engine.SimulatedCrash
import com.lavacrafter.notes.sync.engine.TestClock
import com.lavacrafter.notes.sync.engine.assertConverged
import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.model.ObjectRecord
import com.lavacrafter.notes.sync.model.VersionVector
import com.lavacrafter.notes.sync.state.Ancestor
import com.lavacrafter.notes.sync.state.PeerState
import java.io.File
import java.nio.file.Files
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The sync state on disk: what survives a restart, where it lives, and when it starts over. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PersistentSyncStateStoreTest {
    private val context = RuntimeEnvironment.getApplication()
    private val opened = ArrayList<PersistentSyncStateStore>()
    private val directory: File =
        Files.createTempDirectory(context.noBackupFilesDir.apply { mkdirs() }.toPath(), "sync").toFile()

    private val key = ObjectKey("t", "1")
    private val other = ObjectKey("t", "2")

    @After fun tearDown() {
        opened.forEach { it.close() }
        directory.deleteRecursively()
        PersistentSyncStateStore.defaultDirectory(context).deleteRecursively()
    }

    private fun open(at: File = directory, fingerprint: String? = "this device"): PersistentSyncStateStore =
        PersistentSyncStateStore.open(context, at, fingerprint, allowMainThreadQueries = true).also { opened += it }

    private fun PersistentSyncStateStore.reopen(fingerprint: String? = "this device"): PersistentSyncStateStore {
        close()
        opened -= this
        return open(directory, fingerprint)
    }

    private fun record(key: ObjectKey, sequence: Long, content: String? = "c$sequence") = ObjectRecord(
        key = key,
        version = VersionVector.of(-5L to sequence, Long.MAX_VALUE to 3L),
        hash = content?.let { ContentHash.of(it.toByteArray()) },
        size = content?.length?.toLong() ?: 0,
        sequence = sequence,
        modifiedAtMillis = 1_000 + sequence,
        modifiedBy = "device",
    )

    private val version = VersionVector.of(1L to 1L)

    private fun ancestor(content: ByteArray) = Ancestor(ContentHash.of(content), content, version)

    private fun ancestorFile(store: PersistentSyncStateStore, content: ByteArray) =
        File(store.ancestorDirectory, ContentHash.of(content).toHex())

    /** Fills a store with one of everything. */
    private fun populate(store: PersistentSyncStateStore) {
        store.putLocalRecord(record(key, 1))
        store.putLocalRecord(record(other, 2, content = null))
        store.resetPeer("p", PeerState(10, 20, 0), keepAncestors = false)
        store.putPeerRecords("p", listOf(record(key, 5), record(other, 8)))
        store.putAncestor("p", key, ancestor("shared".toByteArray()))
        store.putAncestor("p", other, Ancestor(null, null, version))
    }

    @Test
    fun everythingSurvivesAReopen() {
        val first = open()
        populate(first)
        val identity = first.instanceId to first.indexId

        val again = first.reopen()

        assertEquals(identity, again.instanceId to again.indexId)
        assertEquals(2, again.localSequence)
        assertEquals(listOf(record(key, 1), record(other, 2, content = null)), again.localRecordsAfter(0))
        assertEquals(PeerState(10, 20, 8), again.peer("p"))
        assertEquals(listOf(record(key, 5), record(other, 8)), again.peerRecords("p"))
        assertEquals("shared", String(again.ancestor("p", key)!!.content!!))
        assertNull(again.ancestor("p", other)!!.hash)
        assertEquals(1, again.storedAncestorContents())
    }

    @Test
    fun aMissingStateStartsANewInstance() {
        // What a restored backup or a reinstall looks like: no_backup/ is not there.
        val elsewhere = File(directory, "restored")
        val first = open()
        val second = open(elsewhere)

        assertNotEquals(first.instanceId, second.instanceId)
        assertNotEquals(first.indexId, second.indexId)
        assertEquals(0, second.localSequence)
        val again = first.reopen()
        assertEquals(first.instanceId, again.instanceId)
        assertEquals(first.indexId, again.indexId)
    }

    @Test
    fun theStateLivesOnlyInNoBackup() {
        val expected = File(context.noBackupFilesDir, "sync")
        assertEquals(expected, PersistentSyncStateStore.defaultDirectory(context))
        val store = PersistentSyncStateStore.open(context, PersistentSyncStateStore.defaultDirectory(context), "this device", allowMainThreadQueries = true)
        opened += store
        populate(store)
        assertEquals(File(expected, "ancestors"), store.ancestorDirectory)
        val dataDirectory = context.filesDir.parentFile!!
        val written = dataDirectory.walkTopDown().filter { it.isFile }.toList()

        // Room keeps an empty lock file for opening under cache/, which backups leave out as well.
        val (inCache, outside) = written.partition { it.startsWith(context.cacheDir) }
        for (file in inCache.filter { it.name.startsWith("state.db") }) assertTrue("$file is a lock file", file.name.endsWith(".lck") && file.length() == 0L)
        val syncFiles = outside.filter { it.name.startsWith("state.db") || it.parentFile?.name == "ancestors" }
        assertTrue("the database and an ancestor were written: $syncFiles", syncFiles.any { it.name == "state.db" } && syncFiles.any { it.parentFile?.name == "ancestors" })
        for (file in syncFiles) assertTrue("$file is under $expected", file.startsWith(expected))
        val databases = context.getDatabasePath("probe").parentFile!!
        assertFalse(databases.walkTopDown().any { it.name.startsWith("state.db") })
        assertFalse(context.filesDir.walkTopDown().any { it.name == "sync" || it.name.startsWith("state.db") })
    }

    @Test
    fun aTransactionCutShortIsGoneAfterARestart() {
        val first = open()
        populate(first)
        val content = "written then rolled back".toByteArray()

        assertThrows(IllegalStateException::class.java) {
            first.transaction {
                first.putLocalRecord(record(key, 3))
                first.putPeerRecords("p", listOf(record(key, 9)))
                first.putAncestor("p", key, ancestor(content))
                throw IllegalStateException("process killed")
            }
        }
        assertFalse("a rolled-back ancestor file is removed at once", ancestorFile(first, content).exists())
        val again = first.reopen()

        assertEquals(2, again.localSequence)
        assertEquals(record(key, 1), again.localRecord(key))
        assertEquals(8, again.peer("p")!!.sequence)
        assertEquals("shared", String(again.ancestor("p", key)!!.content!!))
    }

    @Test
    fun halfWrittenAndUnreferencedAncestorFilesAreRemovedOnOpen() {
        val first = open()
        populate(first)
        val kept = ancestorFile(first, "shared".toByteArray())
        val orphan = ancestorFile(first, "orphan".toByteArray()).apply { writeText("orphan") }
        val halfWritten = File(first.ancestorDirectory, "${orphan.name}.tmp-1234").apply { writeText("orp") }

        first.reopen()

        assertTrue(kept.exists())
        assertFalse(orphan.exists())
        assertFalse(halfWritten.exists())
    }

    @Test
    fun aLargeAncestorIsStoredAndRead() {
        val store = open()
        store.resetPeer("p", PeerState(10, 20, 0), keepAncestors = false)
        val content = Random(7).nextBytes(3 * 1024 * 1024)

        store.putAncestor("p", key, ancestor(content))

        assertArrayEquals(content, store.reopen().ancestor("p", key)!!.content)
    }

    @Test
    fun aMissingOrDamagedAncestorFileMeansNoAncestor() {
        val store = open()
        populate(store)
        store.putAncestor("p", other, ancestor("second".toByteArray()))

        ancestorFile(store, "shared".toByteArray()).writeText("tampered")
        ancestorFile(store, "second".toByteArray()).delete()

        assertNull(store.ancestor("p", key))
        assertNull(store.ancestor("p", other))
        // Storing the same content again repairs the file.
        store.putAncestor("p", key, ancestor("shared".toByteArray()))
        assertEquals("shared", String(store.ancestor("p", key)!!.content!!))
    }

    @Test
    fun aDamagedAncestorIsFoundWhenReadAndStoredAgain() {
        val store = open()
        populate(store)
        val shared = "shared".toByteArray()
        val file = ancestorFile(store, shared)
        file.writeText("SHARED")

        // The check the session makes for every agreed key does not read the content.
        assertTrue(store.hasAncestor("p", key, ContentHash.of(shared), version))
        assertNull(store.ancestor("p", key))
        assertFalse("a file that does not match is deleted when read", file.exists())
        assertFalse(store.hasAncestor("p", key, ContentHash.of(shared), version))
        store.putAncestor("p", key, ancestor(shared))
        assertEquals("shared", String(store.ancestor("p", key)!!.content!!))
    }

    @Test
    fun aRolledBackResetKeepsTheIdentityAndSequence() {
        val store = open()
        populate(store)
        val before = Triple(store.instanceId, store.indexId, store.localSequence)

        assertThrows(IllegalStateException::class.java) {
            store.transaction {
                store.reset()
                store.putLocalRecord(record(other, 1))
                throw IllegalStateException("failed after the reset")
            }
        }

        assertEquals(before, Triple(store.instanceId, store.indexId, store.localSequence))
        assertEquals(before, store.reopen().let { Triple(it.instanceId, it.indexId, it.localSequence) })
    }

    @Test
    fun onlyDamageOrAnUnknownSchemaDropsTheState() {
        assertTrue(PersistentSyncStateStore.isDamaged(SQLiteDatabaseCorruptException("file is not a database")))
        assertTrue(PersistentSyncStateStore.isDamaged(IllegalStateException("Room cannot verify the data integrity")))
        for (e in listOf(
            SQLiteFullException("database or disk is full"),
            SQLiteDiskIOException("disk I/O error"),
            SQLiteDatabaseLockedException("database is locked"),
            SQLiteCantOpenDatabaseException("unable to open database file"),
            SQLiteException("other"),
        )) {
            assertFalse("$e", PersistentSyncStateStore.isDamaged(e))
        }
    }

    @Test
    fun aDamagedDatabaseStartsOver() {
        val first = open()
        populate(first)
        val instance = first.instanceId
        first.close()
        opened -= first
        val databaseFile = File(directory, "state.db")
        SQLiteDatabase.deleteDatabase(databaseFile)
        databaseFile.writeBytes(Random(3).nextBytes(64 * 1024))

        val again = open()

        assertNotEquals(instance, again.instanceId)
        assertEquals(0, again.localSequence)
        assertNull(again.peer("p"))
        assertEquals("ancestor files nobody refers to are removed", 0, again.storedAncestorContents())
    }

    @Test
    fun aDatabaseOfAnotherVersionStartsOver() {
        val first = open()
        populate(first)
        val instance = first.instanceId
        first.close()
        opened -= first
        SQLiteDatabase.openDatabase(File(directory, "state.db").path, null, SQLiteDatabase.OPEN_READWRITE).use { it.version = 99 }

        val again = open()

        assertNotEquals(instance, again.instanceId)
        assertEquals(0, again.localSequence)
        assertNull(again.peer("p"))
        assertEquals(0, again.storedAncestorContents())
    }

    @Test
    fun stateCopiedFromAnotherDeviceStartsOver() {
        val first = open(fingerprint = "device one")
        populate(first)
        val identity = first.instanceId to first.indexId

        val copied = first.reopen(fingerprint = "device two")

        assertNotEquals(identity.first, copied.instanceId)
        assertNotEquals(identity.second, copied.indexId)
        assertEquals(0, copied.localSequence)
        assertNull(copied.peer("p"))
        assertEquals(0, copied.storedAncestorContents())
        // The new state belongs to this device from now on.
        assertEquals(copied.instanceId, copied.reopen(fingerprint = "device two").instanceId)
    }

    @Test
    fun theFingerprintIsAHashOfAndroidId() {
        val fingerprint = PersistentSyncStateStore.deviceFingerprint(context)
        if (fingerprint != null) {
            assertEquals(64, fingerprint.length)
            assertFalse(fingerprint.contains(android.provider.Settings.Secure.getString(context.contentResolver, android.provider.Settings.Secure.ANDROID_ID)))
        }
        android.provider.Settings.Secure.putString(context.contentResolver, android.provider.Settings.Secure.ANDROID_ID, "another")
        assertNotEquals(fingerprint, PersistentSyncStateStore.deviceFingerprint(context))
    }

    @Test
    fun resetStartsOverWithNewIdentities() {
        val store = open()
        populate(store)
        val identity = store.instanceId to store.indexId

        store.reset()

        assertNotEquals(identity.first, store.instanceId)
        assertNotEquals(identity.second, store.indexId)
        assertEquals(0, store.localSequence)
        assertTrue(store.localRecordsAfter(0).isEmpty())
        assertNull(store.peer("p"))
        assertEquals(0, store.storedAncestorContents())
        assertEquals(store.instanceId, store.reopen().instanceId)
    }

    @Test
    fun commitsAreFullySynchronous() {
        assertEquals(2, open().writeConnectionSynchronous())
    }

    @Test
    fun twoReplicasOnDiskConvergeAcrossRestartsAndACrash() {
        val clock = TestClock()
        val random = Random(42)
        val dirA = File(directory, "a")
        val dirB = File(directory, "b")
        val a = Device("device-a", open(dirA), clock)
        val b = Device("device-b", open(dirB), clock)
        val keys = (0 until 5).map { ObjectKey(SET_TYPE, "s$it") } + ObjectKey(OPAQUE_TYPE, "o")
        var token = 0

        fun edit(device: Device) {
            val key = keys.random(random)
            if (key.type == OPAQUE_TYPE) device.put(key, "${device.id}-${token++}".toByteArray())
            else device.editLines(key) { (it ?: emptySet()) + "${device.id}-${token++}" }
        }

        fun restart(device: Device, at: File) {
            (device.state as PersistentSyncStateStore).close()
            device.replaceState(open(at))
        }

        repeat(6) { round ->
            repeat(1 + random.nextInt(6)) { edit(if (random.nextBoolean()) a else b) }
            if (round == 3) edit(a)
            val link = Link(a, b, random)
            if (round == 3) {
                // b dies right after writing the first object it receives, before its index entry is committed.
                b.repository.crashAfterNextWrite = true
                assertThrows(SimulatedCrash::class.java) { link.runToEnd() }
                assertFalse(b.repository.crashAfterNextWrite)
            } else {
                link.runToEnd()
                assertNull(link.failure)
            }
            restart(a, dirA)
            restart(b, dirB)
        }
        val last = Link(a, b, random)
        last.runToEnd()
        assertTrue("finished: ${last.failure}", last.finished)

        assertConverged(a, b)
        val again = Link(a, b, random).apply { runToEnd() }
        assertEquals(0, again.sessionA.stats.recordsSent + again.sessionB.stats.recordsSent)
    }
}
