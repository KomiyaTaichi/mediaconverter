package com.example.data

import kotlinx.coroutines.flow.Flow

class ConvertedRecordRepository(private val dao: ConvertedRecordDao) {
    val allRecords: Flow<List<ConvertedRecordEntity>> = dao.getAllRecords()

    suspend fun insert(record: ConvertedRecordEntity): ConvertedRecordEntity {
        val id = dao.insertRecord(record)
        return record.copy(id = id)
    }

    suspend fun deleteById(id: Long) = dao.deleteById(id)

    suspend fun deleteByIds(ids: List<Long>) {
        if (ids.isNotEmpty()) dao.deleteByIds(ids)
    }

    suspend fun deleteByStatus(status: String) = dao.deleteByStatus(status)

    suspend fun deleteNonFailed() = dao.deleteNonFailed()
}
