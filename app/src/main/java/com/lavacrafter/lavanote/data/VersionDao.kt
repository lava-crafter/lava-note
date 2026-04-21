package com.lavacrafter.notes.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface VersionDao {
    @Query("SELECT * FROM versions WHERE noteId = :noteId ORDER BY createdAt DESC, id DESC")
    fun observeVersionsForNote(noteId: Long): Flow<List<VersionEntity>>

    @Query("SELECT * FROM versions WHERE noteId = :noteId ORDER BY createdAt DESC, id DESC")
    suspend fun getVersionsForNote(noteId: Long): List<VersionEntity>

    @Query("SELECT * FROM versions WHERE noteId = :noteId ORDER BY createdAt DESC, id DESC LIMIT 1")
    suspend fun getLatestVersion(noteId: Long): VersionEntity?

    @Query("SELECT * FROM versions WHERE id = :versionId AND noteId = :noteId LIMIT 1")
    suspend fun getVersion(noteId: Long, versionId: Long): VersionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertVersion(version: VersionEntity): Long

    @Update
    suspend fun updateVersion(version: VersionEntity)

    @Delete
    suspend fun deleteVersion(version: VersionEntity)
}