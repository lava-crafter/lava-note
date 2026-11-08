package com.lavacrafter.notes.pluginpoc

import android.content.Context
import com.lavacrafter.notes.data.plugins.PluginDocumentStore
import com.lavacrafter.plugin.math.MathEditorDraft
import com.lavacrafter.plugin.math.MathProtocol
import java.io.File

internal class PocDocumentStore(context: Context) : AutoCloseable {
    private val store = PluginDocumentStore(File(context.filesDir, "plugin-poc/documents"))
    private val leases = mutableMapOf<String, PluginDocumentStore.Lease>()
    data class Snapshot(val document: MathEditorDraft, val revision: Long, val source: ByteArray?,
        val dirty: Boolean, val sequence: Long, val hasProjection: Boolean)
    init { store.ensureDocument(DOCUMENT_ID, MathProtocol.DOCUMENT_SCHEMA) }

    @Synchronized fun snapshot(): Snapshot {
        val source = store.snapshot(DOCUMENT_ID)
        val draft = store.draft(DOCUMENT_ID)
        val receipt = draft?.transactionId?.let { store.receipt(DOCUMENT_ID, it) }
        val dirty = draft != null && receipt == null
        val usable = draft != null && (dirty || receipt?.revision == source.revision)
        return Snapshot(if (usable) MathEditorDraft.decode(draft!!.bytes) else MathEditorDraft("sin(x)", 1.0, 1.0),
            source.revision, source.source, dirty, draft?.sequence ?: 0, usable || source.source == null)
    }
    @Synchronized fun open(session: String) { leases[session] = store.acquire(DOCUMENT_ID, MathProtocol.DOCUMENT_SCHEMA, session) }
    @Synchronized fun begin(session: String, base: Long, transaction: String) = store.begin(requireNotNull(leases[session]), base, transaction)
    @Synchronized fun commit(session: String, base: Long, transaction: String, length: Int, hash: String): Long =
        store.finish(requireNotNull(leases[session]), base, transaction, length, hash).revision
    @Synchronized fun draft(session: String, base: Long, sequence: Long, document: MathEditorDraft, transaction: String? = null) {
        store.saveDraft(requireNotNull(leases[session]), base, sequence, document.encode(), transaction)
    }
    @Synchronized fun release(session: String) { leases.remove(session)?.let(store::release) }
    @Synchronized fun cancel(session: String) { leases[session]?.let(store::cancelWrites) }
    @Synchronized fun committedRevision(transaction: String) = store.receipt(DOCUMENT_ID, transaction)?.revision
    @Synchronized override fun close() { leases.keys.toList().forEach(::release); store.close() }
    companion object { const val DOCUMENT_ID = "00000000-0000-0000-0000-000000000001" }
}
