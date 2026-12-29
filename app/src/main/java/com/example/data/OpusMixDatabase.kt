package com.example.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(entities = [ConvertedRecordEntity::class], version = 1, exportSchema = false)
abstract class OpusMixDatabase : RoomDatabase() {
    abstract fun convertedRecordDao(): ConvertedRecordDao

    companion object {
        @Volatile
        private var instance: OpusMixDatabase? = null

        fun getInstance(context: Context): OpusMixDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    OpusMixDatabase::class.java,
                    "opusmix_history.db",
                ).build().also { instance = it }
            }
        }
    }
}
