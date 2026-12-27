package app.mbrowser.engine

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import app.mbrowser.core.data.R
import java.io.InputStream
import java.io.OutputStream

data class BackupCreatedFile(
    val actualName: String,
    val openOutput: () -> OutputStream,
)

/** Abstraction over a backup folder tree (Android SAF DocumentTree in prod, local File tree in tests). */
interface BackupTree {
    val displayName: String
    fun createSubdirectory(name: String): BackupTree
    fun listChildDirectories(): List<BackupTree>
    fun findFileByExactOrPrefix(name: String): String?
    fun openInputStream(actualName: String): InputStream
    fun createFile(name: String, mimeType: String): BackupCreatedFile
    fun delete(): Boolean = false
}

/** [BackupTree] backed by Android's Storage Access Framework (`ACTION_OPEN_DOCUMENT_TREE`). */
class SafBackupTree(
    private val resolver: ContentResolver,
    private val treeUri: Uri,
    private val docId: String = DocumentsContract.getTreeDocumentId(treeUri),
    override val displayName: String = "",
) : BackupTree {
    override fun createSubdirectory(name: String): BackupTree {
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        val created = checkNotNull(
            DocumentsContract.createDocument(resolver, parentUri, DocumentsContract.Document.MIME_TYPE_DIR, name),
        ) { dataStr(R.string.backup_err_mkdir, "Failed to create backup folder: %1\$s", name) }
        val createdId = DocumentsContract.getDocumentId(created)
        var actualName = name
        resolver.query(
            created,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) {
                actualName = cursor.getString(0)
            }
        }
        return SafBackupTree(resolver, treeUri, createdId, actualName)
    }

    override fun listChildDirectories(): List<BackupTree> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        val result = mutableListOf<BackupTree>()
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val childId = cursor.getString(0) ?: continue
                val childName = cursor.getString(1).orEmpty()
                val mime = cursor.getString(2).orEmpty()
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    result += SafBackupTree(resolver, treeUri, childId, childName)
                }
            }
        }
        return result
    }

    override fun findFileByExactOrPrefix(name: String): String? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        var exactMatch: String? = null
        var prefixMatch: String? = null
        resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            while (exactMatch == null && cursor.moveToNext()) {
                val childName = cursor.getString(0)
                val mime = cursor.getString(1).orEmpty()
                val isFile = childName != null && mime != DocumentsContract.Document.MIME_TYPE_DIR
                if (isFile && childName == name) {
                    exactMatch = childName
                } else if (isFile && prefixMatch == null && childName.startsWith("$name.")) {
                    prefixMatch = childName
                }
            }
        }
        return exactMatch ?: prefixMatch
    }

    override fun openInputStream(actualName: String): InputStream {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        var targetId: String? = null
        resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            while (targetId == null && cursor.moveToNext()) {
                val childId = cursor.getString(0)
                val childName = cursor.getString(1).orEmpty()
                val mime = cursor.getString(2).orEmpty()
                if (childId != null && mime != DocumentsContract.Document.MIME_TYPE_DIR && childName == actualName) {
                    targetId = childId
                }
            }
        }
        val docUri = DocumentsContract.buildDocumentUriUsingTree(
            treeUri,
            checkNotNull(targetId) {
                dataStr(R.string.backup_err_file_missing, "File not found in backup: %1\$s", actualName)
            },
        )
        return checkNotNull(resolver.openInputStream(docUri)) {
            dataStr(R.string.backup_err_file_open, "Failed to open backup file: %1\$s", actualName)
        }
    }

    override fun createFile(name: String, mimeType: String): BackupCreatedFile {
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        val createdUri = checkNotNull(
            DocumentsContract.createDocument(resolver, parentUri, mimeType, name),
        ) { dataStr(R.string.backup_err_file_create, "Failed to create file in backup folder: %1\$s", name) }
        var actualName = name
        resolver.query(
            createdUri,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) {
                actualName = cursor.getString(0)
            }
        }
        return BackupCreatedFile(actualName) {
            checkNotNull(resolver.openOutputStream(createdUri)) {
                dataStr(R.string.backup_err_stream_open, "Failed to open output stream: %1\$s", actualName)
            }
        }
    }

    override fun delete(): Boolean = runCatching {
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        DocumentsContract.deleteDocument(resolver, docUri)
    }.getOrDefault(false)
}
