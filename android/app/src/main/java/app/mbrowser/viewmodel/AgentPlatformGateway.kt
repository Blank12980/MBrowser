package app.mbrowser.viewmodel

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Base64
import app.mbrowser.R
import app.mbrowser.data.AgentAttachment
import app.mbrowser.data.AgentChatMessage
import app.mbrowser.data.AgentChatQuote
import app.mbrowser.data.AgentConversation
import app.mbrowser.data.AgentSourceLink
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.BrowserTabState
import app.mbrowser.data.ConcurrencyAndCacheSettings
import app.mbrowser.data.LocalLlmEntry
import app.mbrowser.data.MBrowserRepository
import app.mbrowser.data.ResolvedAiModelRuntime
import app.mbrowser.engine.AgentSecretRedactor
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.MBrowserGeckoEngine
import app.mbrowser.engine.PdfTextExtractor
import app.mbrowser.engine.agent.OFFLINE_AGENT_ID
import app.mbrowser.engine.agent.OFFLINE_AGENT_LABEL
import app.mbrowser.engine.appStr
import app.mbrowser.engine.readLocalDocument
import app.mbrowser.engine.readableHtmlText
import app.mbrowser.engine.supportsLocalDocument
import app.mbrowser.rust.AgentTurnResponseDto
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.runAgent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.util.Locale
import java.util.UUID

internal interface AgentPlatformGateway {
    fun saveAgentAttachmentFromMemory(attachment: AgentAttachment): AgentAttachment
    fun saveAgentAttachmentFromUri(uri: Uri, isImage: Boolean, uncompressed: Boolean): AgentAttachment?
    fun readMemoryAttachment(uri: Uri, isImage: Boolean, uncompressed: Boolean, maxBytes: Int): Result<AgentAttachment>
    suspend fun extractAttachmentText(attachment: AgentAttachment, maxChars: Int): String?
    fun compressImageToDataUrl(rawBytes: ByteArray, maxDim: Int, quality: Int): Triple<String, String, Double>
    fun runAgent(payloadJson: String, onEvent: (String) -> String?): AgentTurnResponseDto
}

internal class AndroidAgentPlatformGateway(
    private val appContext: Context,
    private val repo: MBrowserRepository,
) : AgentPlatformGateway {
    override fun saveAgentAttachmentFromMemory(attachment: AgentAttachment): AgentAttachment =
        repo.saveAgentAttachmentFromMemory(attachment)

    override fun saveAgentAttachmentFromUri(uri: Uri, isImage: Boolean, uncompressed: Boolean): AgentAttachment? =
        repo.saveAgentAttachmentFromUri(uri, isImage, uncompressed)

    override fun readMemoryAttachment(
        uri: Uri,
        isImage: Boolean,
        uncompressed: Boolean,
        maxBytes: Int,
    ): Result<AgentAttachment> = runCatching {
        val stream = if (uri.scheme == "file") uri.path?.let { File(it).inputStream() }
        else appContext.contentResolver.openInputStream(uri)
        val bytes = stream?.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var count = input.read(buffer)
            while (count >= 0) {
                check(out.size() + count <= maxBytes) {
                    appStr(R.string.agent_file_limit_24mb, "Size exceeds 24 MiB limit")
                }
                out.write(buffer, 0, count)
                count = input.read(buffer)
            }
            out.toByteArray()
        } ?: error(appStr(R.string.agent_file_open_failed, "Could not open file"))
        check(bytes.isNotEmpty()) { appStr(R.string.agent_file_empty_attachment, "Empty attachment") }
        val name = if (uri.scheme == "content") runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        }.getOrNull() else uri.lastPathSegment
        AgentAttachment(
            filename = name ?: if (isImage) "photo.jpg" else "file",
            localPath = "memory:${UUID.randomUUID()}",
            sizeBytes = bytes.size.toLong(),
            isImage = isImage,
            uncompressed = uncompressed,
            memoryBytes = bytes,
        )
    }

    override suspend fun extractAttachmentText(attachment: AgentAttachment, maxChars: Int): String? {
        val file = File(attachment.localPath)
        val path = file.absolutePath.takeIf { attachment.memoryBytes == null }
        return when {
            attachment.filename.endsWith(".pdf", true) -> runCatching {
                val src = LocalDocumentSource(name = attachment.filename, path = path, bytes = attachment.memoryBytes)
                PdfTextExtractor.extractPlainText(appContext, src, maxChars = maxChars).ifBlank { null }
            }.getOrNull()
            supportsLocalDocument(attachment.filename) -> runCatching {
                readLocalDocument(appContext, LocalDocumentSource(attachment.filename, path = path, bytes = attachment.memoryBytes))
                    .plainText(maxChars)
            }.getOrNull()
            attachment.sizeBytes <= MAX_PLAIN_TEXT_ATT_BYTES -> {
                val ext = attachment.filename.substringAfterLast('.', "").lowercase(Locale.ROOT)
                val bytes = attachment.memoryBytes ?: runCatching { file.readBytes() }.getOrNull()
                bytes?.takeIf { ext in PLAIN_TEXT_EXTS || it.none { byte -> byte == 0.toByte() } }
                    ?.toString(Charsets.UTF_8)?.take(maxChars)
            }
            else -> null
        }
    }

    override fun compressImageToDataUrl(rawBytes: ByteArray, maxDim: Int, quality: Int): Triple<String, String, Double> {
        val comp = RustBridge.compressImage(rawBytes, maxDim, quality)
        val compB64 = if (comp.dataBase64.isNotBlank()) comp.dataBase64 else Base64.encodeToString(rawBytes, Base64.NO_WRAP)
        val compMime = if (comp.dataBase64.isNotBlank()) comp.mimeType else "image/jpeg"
        val compKb = (if (comp.compressedBytes > 0) comp.compressedBytes else rawBytes.size.toLong()).toDouble() / KB_DIVISOR
        return Triple(compB64, compMime, compKb)
    }

    override fun runAgent(payloadJson: String, onEvent: (String) -> String?): AgentTurnResponseDto =
        RustBridge.runAgent(payloadJson, onEvent)

    private companion object {
        const val KB_DIVISOR = 1024.0
        const val MAX_PLAIN_TEXT_ATT_BYTES = 512 * 1024L
        val PLAIN_TEXT_EXTS = setOf(
            "txt", "md", "json", "csv", "xml", "html", "htm", "kt", "java",
            "rs", "py", "js", "ts", "log", "yaml", "yml", "toml", "ini",
        )
    }
}

/**
 * Coordinates the AI assistant UI sheet, conversation history, attachments,
 * cloud/local inference execution, tool streaming, and DOM patch application.
 */
