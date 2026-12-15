package com.waink.irl.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SightingDao {

    @Query("SELECT * FROM vehicle_sightings ORDER BY capturedAtEpochMs DESC")
    fun observeAll(): Flow<List<SightingEntity>>

    @Query("SELECT * FROM vehicle_sightings ORDER BY capturedAtEpochMs DESC")
    suspend fun getAllOnce(): List<SightingEntity>

    @Query("SELECT COUNT(*) FROM vehicle_sightings")
    fun observeCount(): Flow<Int>

    @Query("SELECT * FROM vehicle_sightings WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): SightingEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: SightingEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entities: List<SightingEntity>)

    @Query("DELETE FROM vehicle_sightings WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM vehicle_sightings")
    suspend fun deleteAll()
}
