package com.lavacrafter.notes.pluginpoc

import android.database.sqlite.SQLiteException
import android.os.ParcelFileDescriptor
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lavacrafter.notes.data.plugins.PluginDocumentStore
import com.lavacrafter.plugin.api.document.DocumentEnvelope
import java.io.File
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PluginDocumentRecoveryDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val id = "10000000-0000-0000-0000-000000000001"
    private val txn = "10000000-0000-0000-0000-000000000002"
    private val schema = "example.text/1"
    private fun source(text: String) = DocumentEnvelope(schema, id, text.toByteArray()).encode()
    private fun root(name: String) = File(context.filesDir, "plugin-p4-recovery/$name")
    private fun write(store: PluginDocumentStore, lease: PluginDocumentStore.Lease, base: Long, bytes: ByteArray,
        transaction: String = UUID.randomUUID().toString()): Long {
        ParcelFileDescriptor.AutoCloseOutputStream(store.begin(lease, base, transaction)).use { it.write(bytes) }
        return store.finish(lease, base, transaction, bytes.size, PluginDocumentStore.hash(bytes)).revision
    }

    @Test fun killBeforeCommit() = killAt(PluginDocumentStore.CommitPoint.BeforeCommit)
    @Test fun killAfterCommit() = killAt(PluginDocumentStore.CommitPoint.AfterCommit)
    private fun killAt(point: PluginDocumentStore.CommitPoint) {
        val root = root(point.name).apply { deleteRecursively(); mkdirs() }
        var armed = false
        val store = PluginDocumentStore(root, checkpoint = {
            if (armed && it == point) {
                File(root, "killed-at").outputStream().use { output ->
                    output.write(point.name.toByteArray()); output.fd.sync()
                }
                Process.killProcess(Process.myPid())
                error("Process kill returned")
            }
        })
        val lease = store.acquire(id, schema, "doomed")
        write(store, lease, 0, source("last successful source"))
        store.saveDraft(lease, 1, 2, "new durable draft".toByteArray(), txn)
        armed = true
        write(store, lease, 1, source("new committed source"), txn)
        fail("Expected real process death")
    }

    @Test fun verifyBeforeCommit() = verifyRecovery(PluginDocumentStore.CommitPoint.BeforeCommit, 1)
    @Test fun verifyAfterCommit() = verifyRecovery(PluginDocumentStore.CommitPoint.AfterCommit, 2)
    private fun verifyRecovery(point: PluginDocumentStore.CommitPoint, revision: Long) {
        val root = root(point.name)
        assertEquals(point.name, File(root, "killed-at").readText())
        PluginDocumentStore(root).use { store ->
            val lease = store.acquire(id, schema, "recovered")
            val snapshot = store.snapshot(id)
            assertEquals(revision, snapshot.revision)
            assertArrayEquals(source(if (revision == 1L) "last successful source" else "new committed source"), snapshot.source)
            assertEquals("new durable draft", store.draft(id)!!.bytes.toString(Charsets.UTF_8))
            assertTrue(File(root, "staging").listFiles().orEmpty().isEmpty())
            if (revision == 2L) {
                val bytes = source("new committed source")
                assertEquals(2L, store.finish(lease, 1, txn, bytes.size, PluginDocumentStore.hash(bytes)).revision)
            } else assertNull(store.receipt(id, txn))
            val evidence = File(context.getExternalFilesDir(null), "plugin-p4/recovery-${point.name}.json")
            evidence.parentFile!!.mkdirs()
            evidence.writeText(JSONObject().put("checkpoint", point.name).put("revision", revision)
                .put("draftRecovered", true).put("stagingCleaned", true).put("syncMode", store.synchronousMode()).toString(2))
        }
        root.deleteRecursively()
    }

    @Test fun realQuotaAndCorruptStagingPreserveSource() {
        val root = root("quota").apply { deleteRecursively() }
        try { PluginDocumentStore(root, maxDatabaseBytes = 64 * 1024).use { store ->
            val lease = store.acquire(id, schema, "quota")
            val good = source("safe")
            write(store, lease, 0, good)
            assertThrows(SQLiteException::class.java) { write(store, lease, 1, source("x".repeat(200_000))) }
            assertArrayEquals(good, store.snapshot(id).source)
            val corrupt = UUID.randomUUID().toString()
            ParcelFileDescriptor.AutoCloseOutputStream(store.begin(lease, 1, corrupt)).use { it.write(source("truncated").take(10).toByteArray()) }
            assertThrows(IllegalArgumentException::class.java) { store.finish(lease, 1, corrupt, good.size, PluginDocumentStore.hash(good)) }
            assertEquals(1L, store.snapshot(id).revision)
            assertArrayEquals(good, store.snapshot(id).source)
        } } finally { root.deleteRecursively() }
    }

    @Test fun competingWriterAndRevokedFdCannotPublish() {
        val root = root("lease").apply { deleteRecursively() }
        try { PluginDocumentStore(root).use { first -> PluginDocumentStore(root).use { second ->
            val lease = first.acquire(id, schema, "pane-1")
            assertThrows(IllegalStateException::class.java) { second.acquire(id, schema, "pane-2") }
            first.saveDraft(lease, 0, 1, "preserved".toByteArray())
            val bytes = source("revoked")
            val fd = first.begin(lease, 0, txn)
            first.release(lease)
            ParcelFileDescriptor.AutoCloseOutputStream(fd).use { it.write(bytes) }
            assertThrows(IllegalStateException::class.java) { first.finish(lease, 0, txn, bytes.size, PluginDocumentStore.hash(bytes)) }
            val current = second.acquire(id, schema, "pane-2")
            assertEquals("preserved", second.draft(id)!!.bytes.toString(Charsets.UTF_8))
            assertEquals(1L, write(second, current, 0, source("current")))
        } } } finally { root.deleteRecursively() }
    }
}
