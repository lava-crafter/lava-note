// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.pluginpoc

import android.database.sqlite.SQLiteDatabase
import com.lavacrafter.notes.data.math.MathDocument
import com.lavacrafter.notes.data.plugins.DocumentEnvelope
import com.lavacrafter.notes.data.plugins.PluginDocumentStore
import java.io.File
import java.nio.file.Files
import java.util.UUID
import org.json.JSONObject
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
class PocHostStorageTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private fun root() = Files.createTempDirectory("host-math-").toFile()

    @Test fun localSaveIdsLayoutAndIdempotentReceiptSurviveReopen() {
        val root = root()
        try {
            val tx = UUID.randomUUID().toString()
            val saved = PocDocumentStore(context, root).use { store ->
                val initial = store.open("first")
                val doc = initial.document.copy(expression = "1/3", narrow = true, graphVisible = false, pointX = 2.5)
                assertEquals(1L, store.save(0, tx, 1, doc))
                assertEquals(1L, store.save(0, tx, 1, doc))
                doc
            }
            PocDocumentStore(context, root).use { store ->
                val reopened = store.open("second")
                assertEquals(saved, reopened.document)
                assertEquals(1L, reopened.revision)
                assertFalse(reopened.dirty)
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun oldSourceDraftAndAbandonedHostStagingUpgradeWithoutPublishingThem() {
        val root = root(); val id = PocDocumentStore.DOCUMENT_ID
        try {
            val old = MathDocument(id, UUID.randomUUID().toString(), UUID.randomUUID().toString())
            val envelope = DocumentEnvelope.decode(old.encode())
            val payload = JSONObject(envelope.payload.toString(Charsets.UTF_8)).apply { remove("calculation"); remove("editor"); put("version", 1) }
            val source = DocumentEnvelope(MathDocument.SCHEMA, id, payload.toString().toByteArray()).encode()
            PluginDocumentStore(root).use { store ->
                val lease = store.acquire(id, MathDocument.SCHEMA, "old")
                store.commit(lease, 0, UUID.randomUUID().toString(), source)
                store.saveDraft(lease, 1, 2, """{"schema":"math-editor/1","expression":"x+99","pointX":2,"pointY":3}""".toByteArray())
            }
            SQLiteDatabase.openOrCreateDatabase(File(root, "documents.db"), null).use { db ->
                db.execSQL("CREATE TABLE pending(doc TEXT, txn TEXT, lease TEXT, base INTEGER, file TEXT)")
                db.version = 1
            }
            val abandoned = File(root, "staging/${UUID.randomUUID()}.stage").apply { parentFile!!.mkdirs(); writeText("not committed") }
            PocDocumentStore(context, root).use { store ->
                val snapshot = store.open("new")
                assertEquals("x+99", snapshot.document.expression)
                assertEquals(old.expressionId, snapshot.document.expressionId)
                assertEquals(old.pointId, snapshot.document.pointId)
                assertEquals(1L, snapshot.revision)
                assertArrayEquals(source, snapshot.source)
                assertTrue(snapshot.dirty)
                assertTrue(snapshot.sequence > 2)
                assertFalse(abandoned.exists())
                assertEquals(2L, store.save(1, UUID.randomUUID().toString(), snapshot.sequence, snapshot.document))
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun freshDraftSurvivesRestartAndSecondWriterCannotAcquireIt() {
        val root = root()
        try {
            val initial = PocDocumentStore(context, root).use { first ->
                val snapshot = first.open("first")
                PocDocumentStore(context, root).use { second ->
                    assertThrows(IllegalStateException::class.java) { second.open("second") }
                }
                snapshot.document
            }
            PocDocumentStore(context, root).use { store ->
                assertEquals(initial, store.open("reopened").document)
                assertEquals(0L, store.snapshot().revision)
            }
        } finally { root.deleteRecursively() }
    }
}
