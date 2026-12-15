package com.waink.irl.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [SightingEntity::class],
    version = 2,
    exportSchema = false
)
abstract class WainkDatabase : RoomDatabase() {
    abstract fun sightingDao(): SightingDao

    companion object {
        @Volatile
        private var INSTANCE: WainkDatabase? = null

        fun getInstance(context: Context): WainkDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    WainkDatabase::class.java,
                    "waink_irl.db"
                )
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
