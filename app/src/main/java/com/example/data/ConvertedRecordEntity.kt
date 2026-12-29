package com.example.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "converted_files")
data class ConvertedRecordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val fileName: String,
    val formatName: String,
    val extension: String,
    val mimeType: String,
    val filePath: String,
    val fileSizeBytes: Long,
    val durationMs: Long,
    val sampleRate: Int,
    val channels: Int,
    val bitrateKbps: Int,
    val mergeMode: String,
    val trackCount: Int,
    val sourceSummary: String,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val savedFolderName: String? = null,
    val savedDocumentUri: String? = null,
    val status: String = "COMPLETED",
    val errorMessage: String? = null,
)
