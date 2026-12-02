// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.plugins

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal class PluginDocumentStore(
    private val root: File,
    maxDatabaseBytes: Long = 64L * 1024 * 1024,
    private val processEpoch: String = epoch,
    private val checkpoint: (CommitPoint) -> Unit = {},
) : AutoCloseable {
    enum class CommitPoint { Validated, BeforeCommit, AfterCommit }
    data class Lease(val documentId: String, val token: String)
    data class Snapshot(val id: String, val schema: String, val revision: Long, val source: ByteArray?)
    data class Draft(val base: Long, val sequence: Long, val bytes: ByteArray, val transactionId: String?)
    data class Receipt(val base: Long, val revision: Long, val length: Int, val hash: String)
    private val lock = locks.computeIfAbsent(root.canonicalPath) { Any() }
    private val owned = mutableSetOf<Lease>()
    private val db: SQLiteDatabase

    init {
        synchronized(lock) {
            check(root.mkdirs() || root.isDirectory)
            db = SQLiteDatabase.openOrCreateDatabase(File(root, "documents.db"), null)
            db.rawQuery("PRAGMA journal_mode=PERSIST", null).use { check(it.moveToFirst() && it.getString(0).equals("persist", true)) }
            db.execSQL("PRAGMA synchronous=FULL")
            check(synchronousMode() >= 2) { "Durable SQLite sync required" }
            db.setForeignKeyConstraintsEnabled(true)
            check(db.version in 0..2) { "Unsupported plugin store version" }
            transaction {
                db.execSQL("CREATE TABLE IF NOT EXISTS documents(id TEXT PRIMARY KEY, schema TEXT NOT NULL, revision INTEGER NOT NULL, source BLOB, hash TEXT)")
                db.execSQL("CREATE TABLE IF NOT EXISTS leases(doc TEXT PRIMARY KEY REFERENCES documents(id), token TEXT UNIQUE NOT NULL, owner TEXT NOT NULL, writer TEXT NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS commits(doc TEXT NOT NULL REFERENCES documents(id), txn TEXT NOT NULL, base INTEGER NOT NULL, revision INTEGER NOT NULL, length INTEGER NOT NULL, hash TEXT NOT NULL, PRIMARY KEY(doc,txn))")
                db.execSQL("CREATE TABLE IF NOT EXISTS drafts(doc TEXT PRIMARY KEY REFERENCES documents(id), base INTEGER NOT NULL, sequence INTEGER NOT NULL, bytes BLOB NOT NULL, txn TEXT)")
                db.execSQL("DROP TABLE IF EXISTS pending")
                db.version = 2
                db.delete("leases", "owner<>?", arrayOf(processEpoch))
            }
            File(root, "staging").listFiles().orEmpty()
                .filter { it.isFile && it.extension == "stage" }
                .forEach { check(it.delete()) { "Unable to remove old host staging" } }
            db.setMaximumSize(maxDatabaseBytes)
        }
    }

    fun synchronousMode(): Int = synchronized(lock) {
        db.rawQuery("PRAGMA synchronous", null).use { check(it.moveToFirst()); it.getInt(0) }
    }

    fun ensureDocument(id: String, schema: String): Snapshot = synchronized(lock) {
        DocumentEnvelope(schema, id, byteArrayOf())
        db.execSQL("INSERT OR IGNORE INTO documents(id,schema,revision) VALUES(?,?,0)", arrayOf(id, schema))
        snapshot(id).also { check(it.schema == schema) { "SCHEMA_UNSUPPORTED" } }
    }

    fun acquire(id: String, schema: String, writer: String): Lease = synchronized(lock) {
        DocumentEnvelope(schema, id, byteArrayOf())
        require(writer.length in 1..128)
        val lease = transaction {
            db.execSQL("INSERT OR IGNORE INTO documents(id,schema,revision) VALUES(?,?,0)", arrayOf(id, schema))
            check(snapshot(id).schema == schema) { "SCHEMA_UNSUPPORTED" }
            db.rawQuery("SELECT token,owner,writer FROM leases WHERE doc=?", arrayOf(id)).use {
                if (it.moveToFirst()) {
                    check(it.getString(1) == processEpoch && it.getString(2) == writer) { "LEASE_BUSY" }
                    Lease(id, it.getString(0))
                } else {
                    val token = UUID.randomUUID().toString()
                    db.execSQL("INSERT INTO leases VALUES(?,?,?,?)", arrayOf(id, token, processEpoch, writer))
                    Lease(id, token)
                }
            }
        }
        owned += lease
        lease
    }

    fun snapshot(id: String): Snapshot = synchronized(lock) {
        db.rawQuery("SELECT schema,revision,source,hash FROM documents WHERE id=?", arrayOf(id)).use {
            check(it.moveToFirst()) { "DOCUMENT_MISSING" }
            val bytes = if (it.isNull(2)) null else it.getBlob(2)
            if (bytes != null) {
                check(hash(bytes) == it.getString(3)) { "SOURCE_CORRUPT" }
                val envelope = DocumentEnvelope.decode(bytes)
                check(envelope.documentId == id && envelope.schema == it.getString(0)) { "SOURCE_IDENTITY" }
            }
            Snapshot(id, it.getString(0), it.getLong(1), bytes)
        }
    }

    private fun requireLease(lease: Lease) {
        db.rawQuery("SELECT 1 FROM leases WHERE doc=? AND token=? AND owner=?",
            arrayOf(lease.documentId, lease.token, processEpoch)).use { check(it.moveToFirst()) { "LEASE_EXPIRED" } }
    }

    fun commit(lease: Lease, base: Long, transactionId: String, source: ByteArray): Receipt = synchronized(lock) {
        requireLease(lease); DocumentEnvelope.requireUuid(transactionId)
        val bytes = source.clone()
        require(base >= 0 && bytes.size in 1..DocumentEnvelope.MAX_BYTES)
        val digest = hash(bytes)
        receipt(lease.documentId, transactionId)?.let { previous ->
            check(previous.base == base && previous.length == bytes.size && previous.hash == digest) { "IDEMPOTENCY_MISMATCH" }
            return@synchronized previous
        }
        val envelope = DocumentEnvelope.decode(bytes)
        val current = snapshot(lease.documentId)
        require(envelope.documentId == lease.documentId && envelope.schema == current.schema) { "SOURCE_SCHEMA" }
        checkpoint(CommitPoint.Validated)
        val committed = transaction {
            requireLease(lease)
            check(snapshot(lease.documentId).revision == base && base < Long.MAX_VALUE) { "CONFLICT" }
            val revision = base + 1
            val values = ContentValues().apply { put("source", bytes); put("hash", digest); put("revision", revision) }
            check(db.update("documents", values, "id=? AND revision=?", arrayOf(lease.documentId, base.toString())) == 1) { "CONFLICT" }
            db.execSQL("INSERT INTO commits VALUES(?,?,?,?,?,?)", arrayOf<Any>(lease.documentId, transactionId, base, revision, bytes.size, digest))
            checkpoint(CommitPoint.BeforeCommit)
            Receipt(base, revision, bytes.size, digest)
        }
        checkpoint(CommitPoint.AfterCommit)
        committed
    }

    fun receipt(id: String, transactionId: String): Receipt? = synchronized(lock) {
        db.rawQuery("SELECT base,revision,length,hash FROM commits WHERE doc=? AND txn=?", arrayOf(id, transactionId)).use {
            if (it.moveToFirst()) Receipt(it.getLong(0), it.getLong(1), it.getInt(2), it.getString(3)) else null
        }
    }

    fun saveDraft(lease: Lease, base: Long, sequence: Long, bytes: ByteArray, transactionId: String? = null) = synchronized(lock) {
        requireLease(lease)
        require(bytes.size <= 64 * 1024 && base >= 0 && sequence >= 0)
        transactionId?.let(DocumentEnvelope::requireUuid)
        val old = draft(lease.documentId)
        if (old == null || sequence >= old.sequence) {
            if (old?.sequence == sequence) check(base >= old.base && old.bytes.contentEquals(bytes)) { "DRAFT_SEQUENCE_CONFLICT" }
            val values = ContentValues().apply {
                put("doc", lease.documentId); put("base", base); put("sequence", sequence); put("bytes", bytes)
                put("txn", transactionId ?: old?.takeIf { it.sequence == sequence && it.base == base }?.transactionId)
            }
            db.insertWithOnConflict("drafts", null, values, SQLiteDatabase.CONFLICT_REPLACE).also { check(it != -1L) }
        }
    }

    fun draft(id: String): Draft? = synchronized(lock) {
        db.rawQuery("SELECT base,sequence,bytes,txn FROM drafts WHERE doc=?", arrayOf(id)).use {
            if (it.moveToFirst()) Draft(it.getLong(0), it.getLong(1), it.getBlob(2), it.getString(3)) else null
        }
    }

    fun clearDraft(lease: Lease, sequence: Long) = synchronized(lock) {
        requireLease(lease)
        db.delete("drafts", "doc=? AND sequence=?", arrayOf(lease.documentId, sequence.toString()))
    }

    fun withPublishedSource(id: String, revision: Long, writePlacement: (Snapshot) -> Unit) = synchronized(lock) {
        val current = snapshot(id)
        check(revision > 0 && current.revision == revision && current.source != null) { "SOURCE_NOT_PUBLISHED" }
        writePlacement(current)
    }

    fun release(lease: Lease) = synchronized(lock) {
        db.delete("leases", "doc=? AND token=? AND owner=?", arrayOf(lease.documentId, lease.token, processEpoch))
        owned -= lease
    }

    private fun <T> transaction(block: () -> T): T {
        db.beginTransaction()
        try { return block().also { db.setTransactionSuccessful() } }
        finally { db.endTransaction() }
    }

    override fun close() = synchronized(lock) {
        try { owned.toList().forEach(::release) }
        finally { db.close() }
    }

    companion object {
        private val epoch = UUID.randomUUID().toString()
        private val locks = ConcurrentHashMap<String, Any>()
        fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
