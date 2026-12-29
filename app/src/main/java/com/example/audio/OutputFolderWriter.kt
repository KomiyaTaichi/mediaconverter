package com.example.audio

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.example.R
import java.io.File
import java.io.FileInputStream

/**
 * Writes converted output files directly into a user-selected SAF directory tree
 * without requiring legacy storage permissions or extra AndroidX libraries.
 */
object OutputFolderWriter {

    data class FolderWriteResult(
        val documentUri: Uri,
        val displayName: String,
    )

    fun extractFolderDisplayName(context: Context, treeUri: Uri): String {
        return runCatching {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            context.contentResolver.query(
                docUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx)?.takeIf { it.isNotBlank() } else null
                } else {
                    null
                }
            }
        }.getOrNull() ?: fallbackFolderLabel(context, treeUri)
    }

    fun hasValidWriteAccess(context: Context, treeUriString: String): Boolean {
        val uri = runCatching { Uri.parse(treeUriString) }.getOrNull() ?: return false
        return context.contentResolver.persistedUriPermissions.any { perm ->
            perm.uri == uri && perm.isWritePermission
        }
    }

    fun copyFileIntoFolder(
        context: Context,
        treeUri: Uri,
        sourceFile: File,
        desiredFileName: String,
        mimeType: String,
    ): FolderWriteResult? {
        if (!sourceFile.exists() || sourceFile.length() == 0L) return null
        return runCatching {
            val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
            val createdUri = DocumentsContract.createDocument(
                context.contentResolver,
                parentDocUri,
                mimeType,
                desiredFileName,
            ) ?: return@runCatching null

            context.contentResolver.openOutputStream(createdUri)?.use { out ->
                FileInputStream(sourceFile).use { input ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
                out.flush()
            } ?: run {
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, createdUri) }
                return@runCatching null
            }

            val savedName = queryDisplayName(context, createdUri) ?: desiredFileName
            FolderWriteResult(createdUri, savedName)
        }.getOrNull()
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    private fun fallbackFolderLabel(context: Context, treeUri: Uri): String {
        val fallback = context.getString(R.string.label_selected_folder)
        val last = treeUri.lastPathSegment ?: return fallback
        return last.substringAfter(':', last).ifBlank { fallback }
    }
}
