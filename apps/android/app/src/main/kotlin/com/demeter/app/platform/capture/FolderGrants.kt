package com.demeter.app.platform.capture

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.CancellationSignal
import android.os.Environment
import android.provider.DocumentsContract
import java.io.File

/**
 * Folder and file access through the Storage Access Framework. The user picks one once in the
 * system picker; Demeter keeps a read-only persisted grant to exactly that. This
 * needs no system permission at all — not storage, not media, and not INTERNET, even when
 * it is backed by a cloud provider (the provider's own app does any network I/O).
 */
object FolderGrants {

    private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"

    data class Child(
        val documentId: String,
        val name: String,
        val mimeType: String,
        val lastModifiedMs: Long,
        val uri: Uri,
    )

    /** Where the picker starts. Some phones keep screenshots in DCIM, not Pictures: the folder used last wins. */
    fun screenshotsUri(): Uri = initialUri(
        listOf("Pictures/Screenshots", "DCIM/Screenshots")
            .maxBy { File(Environment.getExternalStorageDirectory(), it).lastModified() },
    )

    /** A hint for the picker's starting folder, e.g. "Documents/DemeterBridge". */
    fun initialUri(relativePath: String): Uri =
        DocumentsContract.buildDocumentUri(EXTERNAL_STORAGE_AUTHORITY, "primary:$relativePath")

    fun persist(context: Context, treeUri: Uri): Boolean = runCatching {
        context.contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        true
    }.getOrDefault(false)

    fun isGranted(context: Context, treeUri: Uri): Boolean =
        context.contentResolver.persistedUriPermissions.any { it.uri == treeUri && it.isReadPermission }

    fun release(context: Context, treeUri: Uri) {
        runCatching {
            context.contentResolver.releasePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** "Pictures/Screenshots" for a primary-storage tree; the raw id otherwise. A single file's address says nothing to a person. */
    fun displayPath(treeUri: Uri): String {
        if (!DocumentsContract.isTreeUri(treeUri)) return "the file you chose"
        val id = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return treeUri.toString()
        return id.substringAfter(':', id).ifBlank { "Internal storage" }
    }

    /** Direct children of the granted folder. Returns null when the grant is gone. */
    fun list(context: Context, treeUri: Uri): List<Child>? = runCatching {
        val parentId = DocumentsContract.getTreeDocumentId(treeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
            buildList {
                while (c.moveToNext()) {
                    val docId = c.getString(0) ?: continue
                    add(
                        Child(
                            documentId = docId,
                            name = c.getString(1).orEmpty(),
                            mimeType = c.getString(2).orEmpty(),
                            lastModifiedMs = if (c.isNull(3)) 0L else c.getLong(3),
                            uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId),
                        ),
                    )
                }
            }
        }
    }.getOrNull()

    /** Reads a small text file (bridge files are a few KB); refuses anything over [maxBytes]. */
    fun readText(context: Context, uri: Uri, signal: CancellationSignal, maxBytes: Int = 64 * 1024): String? = runCatching {
        context.contentResolver.openAssetFileDescriptor(uri, "r", signal)?.createInputStream()?.use { stream ->
            val bytes = stream.readNBytesCompat(maxBytes + 1)
            if (bytes.size > maxBytes) null else bytes.toString(Charsets.UTF_8)
        }
    }.getOrNull()

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() < limit) {
            val n = read(buf, 0, minOf(buf.size, limit - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
