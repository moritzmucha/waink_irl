package com.waink.irl.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SightingDao {

    @Query("SELECT * FROM vehicle_sightings WHERE deletedAtEpochMs IS NULL ORDER BY capturedAtEpochMs DESC")
    fun observeAll(): Flow<List<SightingEntity>>

    @Query("SELECT * FROM vehicle_sightings WHERE deletedAtEpochMs IS NULL ORDER BY capturedAtEpochMs DESC")
    suspend fun getAllOnce(): List<SightingEntity>

    @Query("SELECT COUNT(*) FROM vehicle_sightings WHERE deletedAtEpochMs IS NULL")
    fun observeCount(): Flow<Int>

    @Query("SELECT * FROM vehicle_sightings WHERE deletedAtEpochMs IS NOT NULL ORDER BY deletedAtEpochMs DESC")
    fun observeBinned(): Flow<List<SightingEntity>>

    @Query("SELECT COUNT(*) FROM vehicle_sightings WHERE deletedAtEpochMs IS NOT NULL")
    fun observeBinnedCount(): Flow<Int>

    @Query("SELECT * FROM vehicle_sightings WHERE deletedAtEpochMs IS NOT NULL")
    suspend fun getBinnedOnce(): List<SightingEntity>

    @Query("SELECT * FROM vehicle_sightings WHERE deletedAtEpochMs IS NOT NULL AND deletedAtEpochMs <= :cutoffEpochMs")
    suspend fun getExpiredBinned(cutoffEpochMs: Long): List<SightingEntity>

    @Query("SELECT * FROM vehicle_sightings WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): SightingEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: SightingEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entities: List<SightingEntity>)

    @Query("UPDATE vehicle_sightings SET deletedAtEpochMs = :deletedAtEpochMs WHERE id = :id")
    suspend fun moveToBin(id: Long, deletedAtEpochMs: Long)

    @Query("UPDATE vehicle_sightings SET deletedAtEpochMs = NULL WHERE id = :id")
    suspend fun restoreFromBin(id: Long)

    @Query("DELETE FROM vehicle_sightings WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM vehicle_sightings WHERE deletedAtEpochMs IS NOT NULL")
    suspend fun deleteAllBinned()

    @Query("DELETE FROM vehicle_sightings WHERE deletedAtEpochMs IS NOT NULL AND deletedAtEpochMs <= :cutoffEpochMs")
    suspend fun deleteExpiredBinned(cutoffEpochMs: Long)

    @Query("DELETE FROM vehicle_sightings")
    suspend fun deleteAll()
}
