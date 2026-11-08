package com.lavacrafter.notes.data.plugins

import android.database.sqlite.SQLiteException
import android.os.ParcelFileDescriptor
import com.lavacrafter.plugin.api.document.DocumentEnvelope
import java.io.File
import java.io.IOException
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class PluginDocumentStoreTest {
    private val id = UUID.randomUUID().toString()
    private val schema = "example.text/1"
    private fun source(text: String, documentId: String = id, type: String = schema) =
        DocumentEnvelope(type, documentId, text.toByteArray()).encode()
    private fun root() = java.nio.file.Files.createTempDirectory("plugin-store-").toFile()
    private fun write(store: PluginDocumentStore, lease: PluginDocumentStore.Lease, base: Long, bytes: ByteArray,
        txn: String = UUID.randomUUID().toString()): PluginDocumentStore.Receipt {
        ParcelFileDescriptor.AutoCloseOutputStream(store.begin(lease, base, txn)).use { it.write(bytes) }
        return store.finish(lease, base, txn, bytes.size, PluginDocumentStore.hash(bytes))
    }

    @Test fun sourceAndIdempotentReceiptSurviveReopen() {
        val root = root(); val txn = UUID.randomUUID().toString(); val bytes = source("hello")
        try {
            PluginDocumentStore(root).use { store ->
                val lease = store.acquire(id, schema, "writer")
                assertTrue(store.synchronousMode() >= 2)
                assertEquals(1L, write(store, lease, 0, bytes, txn).revision)
            }
            PluginDocumentStore(root).use { store ->
                val lease = store.acquire(id, schema, "reopened")
                assertArrayEquals(bytes, store.snapshot(id).source)
                assertEquals(1L, store.finish(lease, 0, txn, bytes.size, PluginDocumentStore.hash(bytes)).revision)
                assertEquals(1L, store.snapshot(id).revision)
                assertThrows(IllegalStateException::class.java) { store.begin(lease, 0, UUID.randomUUID().toString()) }
                assertThrows(IllegalStateException::class.java) { store.finish(lease, 0, txn, bytes.size, "different") }
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun invalidHashSchemaAndDocumentIdentityNeverPublish() {
        val root = root()
        try { PluginDocumentStore(root).use { store ->
            val lease = store.acquire(id, schema, "writer")
            for (bytes in listOf(source("wrong id", UUID.randomUUID().toString()), source("wrong schema", type = "example.other/1"))) {
                assertThrows(IllegalArgumentException::class.java) { write(store, lease, 0, bytes) }
                assertEquals(0L, store.snapshot(id).revision)
            }
            val bytes = source("hello"); val txn = UUID.randomUUID().toString()
            ParcelFileDescriptor.AutoCloseOutputStream(store.begin(lease, 0, txn)).use { it.write(bytes) }
            assertThrows(IllegalArgumentException::class.java) { store.finish(lease, 0, txn, bytes.size, "bad") }
            assertNull(store.snapshot(id).source)
            assertEquals(1L, write(store, lease, 0, bytes).revision)
        } } finally { root.deleteRecursively() }
    }

    @Test fun competingWriterAndRevokedTransactionCannotWrite() {
        val root = root()
        try { PluginDocumentStore(root).use { a -> PluginDocumentStore(root).use { b ->
            val old = a.acquire(id, schema, "first")
            assertThrows(IllegalStateException::class.java) { b.acquire(id, schema, "second") }
            val txn = UUID.randomUUID().toString(); val bytes = source("abandoned")
            val stream = ParcelFileDescriptor.AutoCloseOutputStream(a.begin(old, 0, txn))
            a.release(old)
            stream.use { it.write(bytes) }
            val next = b.acquire(id, schema, "second")
            assertThrows(IllegalStateException::class.java) { a.finish(old, 0, txn, bytes.size, PluginDocumentStore.hash(bytes)) }
            assertEquals(1L, write(b, next, 0, source("current")).revision)
        } } } finally { root.deleteRecursively() }
    }

    @Test fun newerDraftSurvivesOldSaveAndRestarts() {
        val root = root(); val txn = UUID.randomUUID().toString()
        try {
            PluginDocumentStore(root).use { store ->
                val lease = store.acquire(id, schema, "writer")
                store.saveDraft(lease, 0, 1, "old".toByteArray(), txn)
                store.saveDraft(lease, 0, 2, "new".toByteArray())
                store.clearDraft(lease, 1)
                store.saveDraft(lease, 0, 1, "old".toByteArray())
                assertEquals("new", store.draft(id)!!.bytes.toString(Charsets.UTF_8))
                store.saveDraft(lease, 0, 2, "new".toByteArray(), txn)
                store.saveDraft(lease, 0, 2, "new".toByteArray())
                assertEquals(txn, store.draft(id)!!.transactionId)
                store.saveDraft(lease, 1, 2, "new".toByteArray(), UUID.randomUUID().toString())
                assertEquals(1L, store.draft(id)!!.base)
            }
            PluginDocumentStore(root).use { assertEquals(2L, it.draft(id)!!.sequence) }
        } finally { root.deleteRecursively() }
    }

    @Test fun failuresBeforeAndAfterCommitHaveUnambiguousRecovery() {
        val root = root(); var failure: PluginDocumentStore.CommitPoint? = null
        try { PluginDocumentStore(root, checkpoint = { if (it == failure) throw IOException("injected $it") }).use { store ->
            val lease = store.acquire(id, schema, "writer"); val first = source("first")
            write(store, lease, 0, first)
            failure = PluginDocumentStore.CommitPoint.BeforeCommit
            assertThrows(IOException::class.java) { write(store, lease, 1, source("not published")) }
            assertArrayEquals(first, store.snapshot(id).source)
            failure = PluginDocumentStore.CommitPoint.AfterCommit
            val txn = UUID.randomUUID().toString(); val second = source("published before ack")
            assertThrows(IOException::class.java) { write(store, lease, 1, second, txn) }
            assertEquals(2L, store.snapshot(id).revision)
            assertArrayEquals(second, store.snapshot(id).source)
            assertEquals(2L, store.finish(lease, 1, txn, second.size, PluginDocumentStore.hash(second)).revision)
        } } finally { root.deleteRecursively() }
    }

    @Test fun actualDatabaseFullRollsBackSourceAndReceipt() {
        val root = root()
        try { PluginDocumentStore(root, maxDatabaseBytes = 64 * 1024).use { store ->
            val lease = store.acquire(id, schema, "writer"); val first = source("first")
            write(store, lease, 0, first)
            val txn = UUID.randomUUID().toString()
            assertThrows(SQLiteException::class.java) { write(store, lease, 1, source("x".repeat(200_000)), txn) }
            assertArrayEquals(first, store.snapshot(id).source)
            assertEquals(1L, store.snapshot(id).revision)
            assertNull(store.receipt(id, txn))
        } } finally { root.deleteRecursively() }
    }

    @Test fun placementCanOnlyFollowPublishedSourceAndItsFailureDoesNotUndoSource() {
        val root = root()
        try { PluginDocumentStore(root).use { store ->
            val lease = store.acquire(id, schema, "writer"); var called = false
            assertThrows(IllegalStateException::class.java) { store.withPublishedSource(id, 0) { called = true } }
            assertFalse(called)
            write(store, lease, 0, source("published"))
            assertThrows(IOException::class.java) { store.withPublishedSource(id, 1) { called = true; throw IOException("placement failure") } }
            assertTrue(called); assertEquals(1L, store.snapshot(id).revision)
        } } finally { root.deleteRecursively() }
    }
}
