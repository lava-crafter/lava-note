// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0

package com.lavacrafter.notes.data.sync

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase

/**
 * The sync state's own database, kept apart from [com.lavacrafter.notes.data.AppDatabase] because
 * it lives in `no_backup/`. It has no migrations: a database of another version is dropped and
 * started over, which the sync state allows (see [PersistentSyncStateStore]).
 */
@Database(
    entities = [
        SyncMetaEntity::class,
        LocalRecordEntity::class,
        PeerEntity::class,
        PeerRecordEntity::class,
        AncestorEntity::class,
    ],
    version = SyncStateDatabase.VERSION,
    exportSchema = false,
)
internal abstract class SyncStateDatabase : RoomDatabase() {
    abstract fun dao(): SyncStateDao

    companion object {
        const val VERSION = 2
    }
}

/** The one row of identity: [id] is always [SyncMetaEntity.ID]. */
@Entity(tableName = "meta")
internal class SyncMetaEntity(
    @PrimaryKey val id: Int,
    val instanceId: Long,
    val indexId: Long,
    val localSequence: Long,
    /** A hash of the device's ANDROID_ID when the state was created; null when there was none. */
    val deviceFingerprint: String?,
) {
    companion object {
        const val ID = 0
    }
}

/**
 * A local index entry. [version] holds the version vector as (instance, counter) pairs of two
 * big-endian 64-bit integers, sorted by instance; [hash] is null for a deleted object.
 */
@Entity(
    tableName = "local_records",
    primaryKeys = ["type", "objectId"],
    indices = [Index(value = ["sequence"], unique = true)],
)
internal class LocalRecordEntity(
    val type: String,
    val objectId: String,
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val version: ByteArray,
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val hash: ByteArray?,
    val size: Long,
    val sequence: Long,
    val modifiedAtMillis: Long,
    val modifiedBy: String,
)

@Entity(tableName = "peers")
internal class PeerEntity(
    @PrimaryKey val deviceId: String,
    val instanceId: Long,
    val indexId: Long,
    val sequence: Long,
)

/** An entry of a peer's index, as [LocalRecordEntity]; [sequence] is the peer's. */
@Entity(tableName = "peer_records", primaryKeys = ["deviceId", "type", "objectId"])
internal class PeerRecordEntity(
    val deviceId: String,
    val type: String,
    val objectId: String,
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val version: ByteArray,
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val hash: ByteArray?,
    val size: Long,
    val sequence: Long,
    val modifiedAtMillis: Long,
    val modifiedBy: String,
)

/**
 * The common ancestor of one object with one peer. Its content is the file named by [hash] in the
 * ancestor directory; a null [hash] means both sides last agreed the object was deleted. [version] is as in
 * [LocalRecordEntity].
 */
@Entity(
    tableName = "ancestors",
    primaryKeys = ["deviceId", "type", "objectId"],
    indices = [Index(value = ["hash"])],
)
internal class AncestorEntity(
    val deviceId: String,
    val type: String,
    val objectId: String,
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val hash: ByteArray?,
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val version: ByteArray,
)

@Dao
internal interface SyncStateDao {
    @Query("SELECT * FROM meta WHERE id = ${SyncMetaEntity.ID}")
    fun meta(): SyncMetaEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun putMeta(meta: SyncMetaEntity)

    @Query("UPDATE meta SET localSequence = :sequence WHERE id = ${SyncMetaEntity.ID}")
    fun setLocalSequence(sequence: Long)

    @Query("SELECT * FROM local_records WHERE type = :type AND objectId = :objectId")
    fun localRecord(type: String, objectId: String): LocalRecordEntity?

    @Query("SELECT * FROM local_records WHERE sequence > :sequence ORDER BY sequence")
    fun localRecordsAfter(sequence: Long): List<LocalRecordEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun putLocalRecord(record: LocalRecordEntity)

    @Query("SELECT deviceId FROM peers")
    fun peerIds(): List<String>

    @Query("SELECT * FROM peers WHERE deviceId = :deviceId")
    fun peer(deviceId: String): PeerEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun putPeer(peer: PeerEntity)

    @Query("UPDATE peers SET sequence = :sequence WHERE deviceId = :deviceId")
    fun setPeerSequence(deviceId: String, sequence: Long)

    @Query("DELETE FROM peers WHERE deviceId = :deviceId")
    fun deletePeer(deviceId: String)

    @Query("SELECT * FROM peer_records WHERE deviceId = :deviceId AND type = :type AND objectId = :objectId")
    fun peerRecord(deviceId: String, type: String, objectId: String): PeerRecordEntity?

    @Query("SELECT * FROM peer_records WHERE deviceId = :deviceId ORDER BY sequence")
    fun peerRecords(deviceId: String): List<PeerRecordEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun putPeerRecords(records: List<PeerRecordEntity>)

    @Query("DELETE FROM peer_records WHERE deviceId = :deviceId")
    fun deletePeerRecords(deviceId: String)

    @Query("SELECT * FROM ancestors WHERE deviceId = :deviceId AND type = :type AND objectId = :objectId")
    fun ancestor(deviceId: String, type: String, objectId: String): AncestorEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun putAncestor(ancestor: AncestorEntity)

    @Query("SELECT DISTINCT hash FROM ancestors WHERE deviceId = :deviceId AND hash IS NOT NULL")
    fun ancestorHashes(deviceId: String): List<ByteArray>

    @Query("DELETE FROM ancestors WHERE deviceId = :deviceId AND type = :type AND objectId = :objectId")
    fun deleteAncestor(deviceId: String, type: String, objectId: String)

    @Query("DELETE FROM ancestors WHERE deviceId = :deviceId")
    fun deleteAncestors(deviceId: String)

    @Query("SELECT EXISTS(SELECT 1 FROM ancestors WHERE hash = :hash)")
    fun isReferenced(hash: ByteArray): Boolean

    @Query("SELECT DISTINCT hash FROM ancestors WHERE hash IS NOT NULL")
    fun referencedHashes(): List<ByteArray>

    @Query("DELETE FROM local_records")
    fun deleteLocalRecords()

    @Query("DELETE FROM peers")
    fun deletePeers()

    @Query("DELETE FROM peer_records")
    fun deleteAllPeerRecords()

    @Query("DELETE FROM ancestors")
    fun deleteAllAncestors()
}
