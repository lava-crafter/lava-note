// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.pluginpoc

import android.content.Context
import com.lavacrafter.notes.data.plugins.PluginDocumentStore
import com.lavacrafter.notes.data.math.MathDocument
import java.io.File

internal class PocDocumentStore(context: Context, directory: File = File(context.filesDir, "plugin-poc/documents")) : AutoCloseable {
    private val store = PluginDocumentStore(directory)
    private var lease: PluginDocumentStore.Lease? = null
    data class Snapshot(val document: MathDocument, val revision: Long, val source: ByteArray?,
        val dirty: Boolean, val sequence: Long)
    init { store.ensureDocument(DOCUMENT_ID, MathDocument.SCHEMA) }

    @Synchronized fun snapshot(): Snapshot {
        val source = store.snapshot(DOCUMENT_ID)
        val formal = source.source?.let(MathDocument::decode) ?: MathDocument.create(DOCUMENT_ID)
        val draft = store.draft(DOCUMENT_ID)
        val receipt = draft?.transactionId?.let { store.receipt(DOCUMENT_ID, it) }
        val dirty = draft != null && receipt == null
        val usable = dirty
        val document = if (!usable) formal else if (draft.bytes.firstOrNull() == '{'.code.toByte())
            MathDocument.recoverOldDraft(draft.bytes, formal) else MathDocument.decode(draft.bytes)
        val withCache = if (document.calculation == null && formal.calculation?.inputHash == com.lavacrafter.notes.data.math.MathCalculation.hash(document.expression))
            document.copy(calculation = formal.calculation) else document
        return Snapshot(withCache, source.revision, source.source, dirty, draft?.sequence ?: 0)
    }
    @Synchronized fun open(writer: String): Snapshot {
        check(lease == null)
        lease = store.acquire(DOCUMENT_ID, MathDocument.SCHEMA, writer)
        val snapshot = snapshot()
        val draft = store.draft(DOCUMENT_ID)
        val bytes = snapshot.document.copy(calculation = null).encode()
        if (snapshot.source == null && draft == null)
            store.saveDraft(requireNotNull(lease), 0, 0, bytes)
        else if (draft != null && !draft.bytes.contentEquals(bytes))
            store.saveDraft(requireNotNull(lease), draft.base, draft.sequence + 1, bytes, draft.transactionId)
        return snapshot()
    }
    @Synchronized fun save(base: Long, transaction: String, sequence: Long, document: MathDocument): Long {
        val lease = requireNotNull(lease)
        val bytes = document.copy(calculation = document.calculation?.copy(revision = base + 1)).encode()
        store.saveDraft(lease, base, sequence, document.copy(calculation = null).encode(), transaction)
        return store.commit(lease, base, transaction, bytes).revision
    }
    @Synchronized fun draft(base: Long, sequence: Long, document: MathDocument) {
        store.saveDraft(requireNotNull(lease), base, sequence, document.copy(calculation = null).encode())
    }
    @Synchronized override fun close() { store.close(); lease = null }
    companion object { const val DOCUMENT_ID = "00000000-0000-0000-0000-000000000001" }
}
