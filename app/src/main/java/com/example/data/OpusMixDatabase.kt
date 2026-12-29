package com.example.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [ConvertedRecordEntity::class], version = 3, exportSchema = false)
abstract class OpusMixDatabase : RoomDatabase() {
    abstract fun convertedRecordDao(): ConvertedRecordDao

    companion object {
        @Volatile
        private var instance: OpusMixDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE converted_files ADD COLUMN savedFolderName TEXT")
                db.execSQL("ALTER TABLE converted_files ADD COLUMN savedDocumentUri TEXT")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE converted_files ADD COLUMN status TEXT NOT NULL DEFAULT 'COMPLETED'")
                db.execSQL("ALTER TABLE converted_files ADD COLUMN errorMessage TEXT")
            }
        }

        fun getInstance(context: Context): OpusMixDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    OpusMixDatabase::class.java,
                    "opusmix_history.db",
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
