// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.sync

import android.annotation.SuppressLint
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.lavacrafter.notes.sync.model.ContentHash
import com.lavacrafter.notes.sync.model.ObjectKey
import com.lavacrafter.notes.sync.model.ObjectRecord
import com.lavacrafter.notes.sync.model.VersionVector
import com.lavacrafter.notes.sync.state.Ancestor
import com.lavacrafter.notes.sync.state.PeerState
import com.lavacrafter.notes.sync.state.SyncStateStore
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Callable

/**
 * The sync state on disk: a SQLite database (`state.db`) and a directory of common ancestor
 * contents (`ancestors/`, see [AncestorFiles]), both in [directory], by default
 * `no_backup/sync/` so that backups and device-to-device transfers never carry it.
 *
 * Every write method is one SQLite transaction, and [transaction] joins several into one. Commits
 * are durable when they return: the database runs with `synchronous=FULL`, whatever journal mode
 * the platform chose, so state a peer was told about survives a power loss too.
 *
 * The state starts over (new [instanceId] and [indexId], nothing else) whenever it may be older
 * than what a peer saw or cannot be read: when the database is missing (a restored backup or a
 * reinstall), of another version, damaged, or was created on another device (its ANDROID_ID hash
 * differs, so the data directory was copied). Starting over only makes the next session compare
 * everything again.
 *
 * Safe to use from several threads: every method holds the store's lock, and a [transaction]
 * holds it until it ends. Open one store per directory and process.
 */
class PersistentSyncStateStore private constructor(
    private val database: SyncStateDatabase,
    val directory: File,
    private val deviceFingerprint: String?,
) : SyncStateStore, Closeable {

    private val dao = database.dao()
    private val files = AncestorFiles(File(directory, ANCESTORS_DIRECTORY))
    private val lock = Any()
    private val random = SecureRandom()

    private var meta: SyncMetaEntity
    private var depth = 0

    /** Ancestor contents that lost a reference in the running transaction; deleted after the commit if still unused. */
    private val released = HashSet<ContentHash>()

    /** Ancestor contents written in the running transaction; deleted after a rollback if unused. */
    private val written = HashSet<ContentHash>()

    init {
        val stored = dao.meta()
        meta = when {
            stored == null -> database.runInTransaction(Callable { startOver(null, "no sync state yet") })
            stored.deviceFingerprint != deviceFingerprint ->
                database.runInTransaction(Callable { startOver(stored, "sync state was created on another device") })
            else -> stored
        }
        val referenced = dao.referencedHashes().mapTo(HashSet()) { ContentHash.fromBytes(it).toHex() }
        val removed = files.deleteAllExcept(referenced)
        if (removed > 0) Log.i(TAG, "removed $removed unreferenced ancestor files")
        released.clear()
    }

    override val instanceId: Long get() = synchronized(lock) { meta.instanceId }

    override val indexId: Long get() = synchronized(lock) { meta.indexId }

    override val localSequence: Long get() = synchronized(lock) { meta.localSequence }

    override fun localRecord(key: ObjectKey): ObjectRecord? = synchronized(lock) {
        dao.localRecord(key.type, key.id)?.toModel()
    }

    override fun localRecordsAfter(sequence: Long): List<ObjectRecord> = synchronized(lock) {
        dao.localRecordsAfter(sequence).map { it.toModel() }
    }

    override fun putLocalRecord(record: ObjectRecord) = transaction {
        require(record.sequence == meta.localSequence + 1) { "expected sequence ${meta.localSequence + 1}, got ${record.sequence}" }
        dao.putLocalRecord(record.toLocalEntity())
        dao.setLocalSequence(record.sequence)
        meta = meta.copy(localSequence = record.sequence)
    }

    override fun peerIds(): Set<String> = synchronized(lock) { dao.peerIds().toSet() }

    override fun peer(deviceId: String): PeerState? = synchronized(lock) {
        dao.peer(deviceId)?.let { PeerState(it.instanceId, it.indexId, it.sequence) }
    }

    override fun peerRecord(deviceId: String, key: ObjectKey): ObjectRecord? = synchronized(lock) {
        dao.peerRecord(deviceId, key.type, key.id)?.toModel()
    }

    override fun peerRecords(deviceId: String): List<ObjectRecord> = synchronized(lock) {
        dao.peerRecords(deviceId).map { it.toModel() }
    }

    override fun resetPeer(deviceId: String, state: PeerState, keepAncestors: Boolean) = transaction {
        dao.deletePeerRecords(deviceId)
        if (!keepAncestors) dropAncestors(deviceId)
        dao.putPeer(PeerEntity(deviceId, state.instanceId, state.indexId, 0))
    }

    override fun putPeerRecords(deviceId: String, records: List<ObjectRecord>) = transaction {
        val peer = dao.peer(deviceId) ?: error("unknown peer $deviceId")
        var sequence = peer.sequence
        for (record in records) {
            require(record.sequence > sequence) { "peer records must come in increasing sequence order" }
            sequence = record.sequence
        }
        dao.putPeerRecords(records.map { it.toPeerEntity(deviceId) })
        dao.setPeerSequence(deviceId, sequence)
    }

    override fun ancestor(deviceId: String, key: ObjectKey): Ancestor? = synchronized(lock) {
        val row = dao.ancestor(deviceId, key.type, key.id) ?: return null
        val hash = row.hash?.let(ContentHash::fromBytes) ?: return Ancestor(null, null, row.version.toVersion())
        // Without its content the ancestor is unknown: the next merge is a two-way one.
        val content = files.read(hash) ?: return null
        Ancestor(hash, content, row.version.toVersion())
    }

    /** Compares with the stored hash and version and checks that the file is there, without reading the content. */
    override fun hasAncestor(deviceId: String, key: ObjectKey, hash: ContentHash?, version: VersionVector): Boolean = synchronized(lock) {
        val row = dao.ancestor(deviceId, key.type, key.id) ?: return false
        if (row.hash?.let(ContentHash::fromBytes) != hash || row.version.toVersion() != version) return false
        hash == null || files.file(hash).isFile
    }

    override fun putAncestor(deviceId: String, key: ObjectKey, ancestor: Ancestor) = transaction {
        dao.peer(deviceId) ?: error("unknown peer $deviceId")
        val old = dao.ancestor(deviceId, key.type, key.id)?.hash?.let(ContentHash::fromBytes)
        if (ancestor.hash != null) {
            files.write(ancestor.hash!!, ancestor.content!!)
            written += ancestor.hash!!
        }
        dao.putAncestor(AncestorEntity(deviceId, key.type, key.id, ancestor.hash?.toByteArray(), ancestor.version.toBytes()))
        if (old != null && old != ancestor.hash) released += old
    }

    override fun removeAncestor(deviceId: String, key: ObjectKey) = transaction {
        dao.ancestor(deviceId, key.type, key.id)?.hash?.let { released += ContentHash.fromBytes(it) }
        dao.deleteAncestor(deviceId, key.type, key.id)
    }

    override fun forgetPeer(deviceId: String) = transaction {
        dao.deletePeer(deviceId)
        dao.deletePeerRecords(deviceId)
        dropAncestors(deviceId)
    }

    override fun <T> transaction(block: () -> T): T = synchronized(lock) {
        if (depth > 0) return block()
        depth = 1
        // The committed row: what a rollback leaves in the database. Restored from here, not read
        // back, so that a database error after the rollback cannot leave values that were never stored.
        val committed = meta
        val result = try {
            database.runInTransaction(Callable { block() })
        } catch (e: Throwable) {
            meta = committed
            try {
                afterRollback()
            } catch (cleanup: Throwable) {
                e.addSuppressed(cleanup)
            }
            throw e
        } finally {
            depth = 0
        }
        afterCommit()
        result
    }

    /**
     * Starts over: a new [instanceId] and [indexId], and no entries, peers or ancestors. For when
     * the local data may have gone back in time in a way the store cannot see.
     */
    fun reset() {
        transaction { meta = startOver(meta, "reset requested") }
    }

    override fun close() {
        synchronized(lock) { database.close() }
    }

    /** `PRAGMA synchronous` of the connection that writes: 2 is FULL. */
    @VisibleForTesting
    fun writeConnectionSynchronous(): Int = pragmaOnWriteConnection("synchronous").toInt()

    /** `PRAGMA journal_mode` of the connection that writes, for device test logs. */
    @VisibleForTesting
    fun writeConnectionJournalMode(): String = pragmaOnWriteConnection("journal_mode")

    /** Distinct ancestor contents on disk, for tests. */
    @VisibleForTesting
    fun storedAncestorContents(): Int = synchronized(lock) { files.names().size }

    @VisibleForTesting
    internal val ancestorDirectory: File get() = files.directory

    private fun pragmaOnWriteConnection(name: String): String = transaction {
        // Inside a transaction the query runs on the connection that holds it, which is the one writes use.
        database.openHelper.writableDatabase.query("PRAGMA $name").use { cursor ->
            check(cursor.moveToFirst()) { "PRAGMA $name returned nothing" }
            cursor.getString(0)
        }
    }

    /** Clears everything and writes new identities, different from [previous]'s; inside a transaction. */
    private fun startOver(previous: SyncMetaEntity?, reason: String): SyncMetaEntity {
        dao.referencedHashes().mapTo(released, ContentHash::fromBytes)
        dao.deleteAllAncestors()
        dao.deleteAllPeerRecords()
        dao.deletePeers()
        dao.deleteLocalRecords()
        var instance: Long
        do instance = random.nextLong() while (instance == 0L || instance == previous?.instanceId)
        var index: Long
        do index = random.nextLong() while (index == 0L || index == previous?.indexId)
        val fresh = SyncMetaEntity(SyncMetaEntity.ID, instance, index, 0, deviceFingerprint)
        dao.putMeta(fresh)
        Log.i(TAG, "new sync instance: $reason")
        return fresh
    }

    private fun dropAncestors(deviceId: String) {
        dao.ancestorHashes(deviceId).mapTo(released, ContentHash::fromBytes)
        dao.deleteAncestors(deviceId)
    }

    /** Committed already: a failure here only leaves files behind, which the next open removes. */
    private fun afterCommit() {
        try {
            deleteUnreferenced(released)
        } catch (e: Exception) {
            Log.w(TAG, "unused ancestor files stay until the next open: $e")
        } finally {
            released.clear()
            written.clear()
        }
    }

    /** Rolled back already: a failure here only leaves files behind, which the next open removes. */
    private fun afterRollback() {
        released.clear()
        try {
            deleteUnreferenced(written)
        } finally {
            written.clear()
        }
    }

    private fun deleteUnreferenced(hashes: Collection<ContentHash>) {
        for (hash in hashes) if (!dao.isReferenced(hash.toByteArray())) files.delete(hash)
    }

    private fun SyncMetaEntity.copy(localSequence: Long) =
        SyncMetaEntity(id, instanceId, indexId, localSequence, deviceFingerprint)

    companion object {
        private const val TAG = "SyncStateStore"
        private const val DATABASE_FILE = "state.db"
        private const val ANCESTORS_DIRECTORY = "ancestors"
        private const val FULL = 2

        /** Where the app keeps its sync state: `no_backup/sync/`, which backups never include. */
        fun defaultDirectory(context: Context): File = File(context.noBackupFilesDir, "sync")

        /**
         * Opens the sync state in [directory], creating it or starting it over as needed (see the
         * class description). Does disk I/O: call it off the main thread.
         */
        fun open(
            context: Context,
            directory: File = defaultDirectory(context),
            deviceFingerprint: String? = deviceFingerprint(context),
        ): PersistentSyncStateStore = open(context, directory, deviceFingerprint, allowMainThreadQueries = false)

        @VisibleForTesting
        internal fun open(
            context: Context,
            directory: File,
            deviceFingerprint: String?,
            allowMainThreadQueries: Boolean,
        ): PersistentSyncStateStore {
            // Checked here, so that Room's main-thread check is not taken for a damaged database below.
            check(allowMainThreadQueries || Looper.myLooper() != Looper.getMainLooper()) { "open the sync state off the main thread" }
            check(directory.isDirectory || directory.mkdirs()) { "cannot create ${directory.path}" }
            val databaseFile = File(directory, DATABASE_FILE)
            val database = try {
                openDatabase(context, databaseFile, allowMainThreadQueries)
            } catch (e: RuntimeException) {
                // Only a damaged file or a schema this version does not know drops the state. Any
                // other error (a full disk, an I/O error, a lock) says nothing about the file, and
                // starting over would make every peer compare everything again: it is thrown.
                if (!isDamaged(e)) throw e
                Log.w(TAG, "sync state cannot be opened, starting over: $e")
                SQLiteDatabase.deleteDatabase(databaseFile)
                openDatabase(context, databaseFile, allowMainThreadQueries)
            }
            return try {
                val synchronous = database.runInTransaction(Callable {
                    // Inside a transaction the query runs on the connection that writes.
                    database.openHelper.writableDatabase.query("PRAGMA synchronous").use { it.moveToFirst(); it.getInt(0) }
                })
                check(synchronous == FULL) { "sync state database runs with synchronous=$synchronous, not FULL" }
                PersistentSyncStateStore(database, directory, deviceFingerprint)
            } catch (e: Throwable) {
                database.close()
                throw e
            }
        }

        /**
         * A damaged file (SQLite reports a file that is not a database as corrupt too) or a schema
         * Room cannot use: an identity hash that does not match, or a version without a migration
         * that the destructive fallback does not cover.
         */
        @VisibleForTesting
        internal fun isDamaged(e: Throwable): Boolean =
            e is SQLiteDatabaseCorruptException || e is IllegalStateException

        private fun openDatabase(context: Context, file: File, allowMainThreadQueries: Boolean): SyncStateDatabase {
            val database = Room.databaseBuilder(context.applicationContext, SyncStateDatabase::class.java, file.absolutePath)
                .fallbackToDestructiveMigration(dropAllTables = true)
                .addCallback(object : RoomDatabase.Callback() {
                    override fun onOpen(db: SupportSQLiteDatabase) {
                        // Android's default for WAL is NORMAL, which can lose the last commits on power loss.
                        db.execSQL("PRAGMA synchronous = FULL")
                    }
                })
                .apply { if (allowMainThreadQueries) allowMainThreadQueries() }
                .build()
            try {
                // Open now, so that a damaged file or an unknown schema shows here and not on first use.
                database.dao().meta()
            } catch (e: Throwable) {
                database.close()
                throw e
            }
            return database
        }

        /**
         * A hash of the device's ANDROID_ID, which differs on another device (and for another
         * signing key or user), or null if the device has none. Only the hash is stored.
         */
        @SuppressLint("HardwareIds")
        fun deviceFingerprint(context: Context): String? {
            val androidId = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) ?: return null
            val digest = MessageDigest.getInstance("SHA-256").digest("lava-note-sync:$androidId".toByteArray())
            return digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }

        private fun ByteArray.toVersion(): VersionVector {
            require(size % 16 == 0) { "version of $size bytes" }
            val buffer = ByteBuffer.wrap(this)
            return VersionVector.of(List(size / 16) { buffer.long to buffer.long })
        }

        private fun VersionVector.toBytes(): ByteArray {
            val pairs = entries
            val buffer = ByteBuffer.allocate(pairs.size * 16)
            for ((instance, counter) in pairs) buffer.putLong(instance).putLong(counter)
            return buffer.array()
        }

        private fun LocalRecordEntity.toModel() = ObjectRecord(
            key = ObjectKey(type, objectId),
            version = version.toVersion(),
            hash = hash?.let(ContentHash::fromBytes),
            size = size,
            sequence = sequence,
            modifiedAtMillis = modifiedAtMillis,
            modifiedBy = modifiedBy,
        )

        private fun PeerRecordEntity.toModel() = ObjectRecord(
            key = ObjectKey(type, objectId),
            version = version.toVersion(),
            hash = hash?.let(ContentHash::fromBytes),
            size = size,
            sequence = sequence,
            modifiedAtMillis = modifiedAtMillis,
            modifiedBy = modifiedBy,
        )

        private fun ObjectRecord.toLocalEntity() = LocalRecordEntity(
            key.type, key.id, version.toBytes(), hash?.toByteArray(), size, sequence, modifiedAtMillis, modifiedBy,
        )

        private fun ObjectRecord.toPeerEntity(deviceId: String) = PeerRecordEntity(
            deviceId, key.type, key.id, version.toBytes(), hash?.toByteArray(), size, sequence, modifiedAtMillis, modifiedBy,
        )
    }
}
