package com.example.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ConvertedRecordDao {
    @Query("SELECT * FROM converted_files ORDER BY createdAtMillis DESC")
    fun getAllRecords(): Flow<List<ConvertedRecordEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRecord(record: ConvertedRecordEntity): Long

    @Query("DELETE FROM converted_files WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM converted_files WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    @Query("DELETE FROM converted_files WHERE status = :status")
    suspend fun deleteByStatus(status: String)

    @Query("DELETE FROM converted_files WHERE status != 'FAILED'")
    suspend fun deleteNonFailed()
}
