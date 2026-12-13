package app.mbrowser.engine.book

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.Locale

@Serializable
data class SavedAudioChunkMeta(
    val sectionIndex: Int,
    val chunkIndex: Int,
    val textHash: String,
    val fileName: String,
    val mimeType: String = "audio/mpeg",
    val rawText: String = "",
    val markedText: String = "",
    val emotionSummary: String = "",
    val usedToolCall: Boolean = false,
    val durationMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val createdAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class BookAudioManifest(
    val bookId: String,
    val bookTitle: String = "",
    val ttsModelName: String = "",
    val skillName: String = "",
    val entries: Map<String, SavedAudioChunkMeta> = emptyMap(),
)

@Serializable
data class SavedChunkMarkupMeta(
    val sectionIndex: Int,
    val chunkIndex: Int,
    val textHash: String,
    val rawText: String = "",
    val markedText: String = "",
    val emotionSummary: String = "",
    val voiceOverride: String? = null,
    val usedToolCall: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class BookMarkupManifest(
    val bookId: String,
    val ttsModelId: String = "",
    val skillName: String = "",
    val entries: Map<String, SavedChunkMarkupMeta> = emptyMap(),
)

/**
 * Persistent per-book, per-voice/skill audio chunk storage.
 * Writes audio chunks atomically so interrupted synthesis never leaves corrupt media files.
 */
class BookAudioChunkStore(private val baseDir: File) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }
    private val manifestCache = HashMap<String, BookAudioManifest>()
    private val markupManifestCache = HashMap<String, BookMarkupManifest>()

    private fun safeKeySegment(value: String): String =
        value.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "default" }

    private fun cacheCompositeKey(bookId: String, key: String): String =
        "${safeKeySegment(bookId)}::${safeKeySegment(key)}"

    private fun profileDir(bookId: String, profileKey: String): File {
        val safeBook = bookId.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "default" }
        val safeProf = profileKey.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "default" }
        return File(File(baseDir, safeBook), safeProf).apply { mkdirs() }
    }

    private fun manifestFile(bookId: String, profileKey: String): File =
        File(profileDir(bookId, profileKey), "manifest.json")

    private fun markupDir(bookId: String, markupKey: String): File {
        val safeBook = bookId.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "default" }
        val safeKey = markupKey.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "default" }
        return File(File(baseDir, safeBook), "markup_$safeKey").apply { mkdirs() }
    }

    private fun markupManifestFile(bookId: String, markupKey: String): File =
        File(markupDir(bookId, markupKey), "manifest.json")

    private fun entryKey(sectionIndex: Int, chunkIndex: Int, textHash: String): String =
        "$sectionIndex:$chunkIndex:$textHash"

    @Synchronized
    fun loadMarkupManifest(bookId: String, markupKey: String): BookMarkupManifest {
        val cacheKey = cacheCompositeKey(bookId, markupKey)
        markupManifestCache[cacheKey]?.let { return it }
        val file = markupManifestFile(bookId, markupKey)
        val loaded = if (!file.isFile) {
            BookMarkupManifest(bookId = bookId)
        } else {
            runCatching {
                json.decodeFromString<BookMarkupManifest>(file.readText(Charsets.UTF_8))
            }.getOrElse { BookMarkupManifest(bookId = bookId) }
        }
        markupManifestCache[cacheKey] = loaded
        return loaded
    }

    @Synchronized
    private fun saveMarkupManifest(bookId: String, markupKey: String, manifest: BookMarkupManifest) {
        val file = markupManifestFile(bookId, markupKey)
        val tmp = File(file.parentFile, "manifest.json.tmp")
        val content = json.encodeToString(manifest)
        tmp.writeText(content, Charsets.UTF_8)
        if (file.exists()) file.delete()
        if (!tmp.renameTo(file)) {
            file.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
        markupManifestCache[cacheCompositeKey(bookId, markupKey)] = manifest
    }

    @Synchronized
    fun getMarkup(bookId: String, markupKey: String, plan: TtsChunkPlan): SavedChunkMarkupMeta? {
        val manifest = loadMarkupManifest(bookId, markupKey)
        return manifest.entries[entryKey(plan.sectionIndex, plan.chunkIndex, plan.textHash)]
            ?.takeIf { it.markedText.isNotBlank() }
    }

    @Synchronized
    fun saveMarkup(
        bookId: String,
        markupKey: String,
        ttsModelId: String,
        skillName: String,
        plan: TtsChunkPlan,
        markedText: String,
        emotionSummary: String,
        voiceOverride: String? = null,
        usedToolCall: Boolean = false,
    ): SavedChunkMarkupMeta {
        val meta = SavedChunkMarkupMeta(
            sectionIndex = plan.sectionIndex,
            chunkIndex = plan.chunkIndex,
            textHash = plan.textHash,
            rawText = plan.text,
            markedText = markedText,
            emotionSummary = emotionSummary,
            voiceOverride = voiceOverride,
            usedToolCall = usedToolCall,
        )
        val old = loadMarkupManifest(bookId, markupKey)
        val key = entryKey(plan.sectionIndex, plan.chunkIndex, plan.textHash)
        saveMarkupManifest(
            bookId = bookId,
            markupKey = markupKey,
            manifest = old.copy(
                bookId = bookId,
                ttsModelId = ttsModelId.ifBlank { old.ttsModelId },
                skillName = skillName.ifBlank { old.skillName },
                entries = old.entries + (key to meta),
            ),
        )
        return meta
    }

    @Synchronized
    fun deleteMarkup(bookId: String, markupKey: String, plan: TtsChunkPlan) {
        val key = entryKey(plan.sectionIndex, plan.chunkIndex, plan.textHash)
        val old = loadMarkupManifest(bookId, markupKey)
        if (key in old.entries) {
            saveMarkupManifest(bookId, markupKey, old.copy(entries = old.entries - key))
        }
    }

    @Synchronized
    fun loadManifest(bookId: String, profileKey: String): BookAudioManifest {
        val cacheKey = cacheCompositeKey(bookId, profileKey)
        manifestCache[cacheKey]?.let { return it }
        val file = manifestFile(bookId, profileKey)
        val loaded = if (!file.isFile) {
            BookAudioManifest(bookId = bookId)
        } else {
            runCatching {
                json.decodeFromString<BookAudioManifest>(file.readText(Charsets.UTF_8))
            }.getOrElse { BookAudioManifest(bookId = bookId) }
        }
        manifestCache[cacheKey] = loaded
        return loaded
    }

    @Synchronized
    private fun saveManifest(bookId: String, profileKey: String, manifest: BookAudioManifest) {
        val file = manifestFile(bookId, profileKey)
        val tmp = File(file.parentFile, "manifest.json.tmp")
        val content = json.encodeToString(manifest)
        tmp.writeText(content, Charsets.UTF_8)
        if (file.exists()) file.delete()
        if (!tmp.renameTo(file)) {
            file.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
        manifestCache[cacheCompositeKey(bookId, profileKey)] = manifest
    }

    @Synchronized
    fun getChunkFile(bookId: String, profileKey: String, plan: TtsChunkPlan): Pair<File, SavedAudioChunkMeta>? {
        val manifest = loadManifest(bookId, profileKey)
        val meta = manifest.entries[entryKey(plan.sectionIndex, plan.chunkIndex, plan.textHash)] ?: return null
        val file = File(profileDir(bookId, profileKey), meta.fileName)
        if (!file.isFile || file.length() <= 0L) return null
        return file to meta
    }

    @Synchronized
    fun saveChunk(
        bookId: String,
        profileKey: String,
        bookTitle: String,
        ttsModelName: String,
        skillName: String,
        plan: TtsChunkPlan,
        audioBytes: ByteArray,
        fileExtension: String,
        mimeType: String,
        markedText: String,
        emotionSummary: String,
        usedToolCall: Boolean,
        durationMs: Long = 0L,
    ): Pair<File, SavedAudioChunkMeta> {
        val dir = profileDir(bookId, profileKey)
        val cleanExt = fileExtension.trim().lowercase(Locale.ROOT).ifBlank { "mp3" }
        val fileName = String.format(
            Locale.US,
            "s%04d_c%04d_%s.%s",
            plan.sectionIndex,
            plan.chunkIndex,
            plan.textHash.take(8),
            cleanExt,
        )
        val dest = File(dir, fileName)
        val tmp = File(dir, "$fileName.tmp")
        tmp.writeBytes(audioBytes)
        if (dest.exists()) dest.delete()
        if (!tmp.renameTo(dest)) {
            dest.writeBytes(audioBytes)
            tmp.delete()
        }

        val meta = SavedAudioChunkMeta(
            sectionIndex = plan.sectionIndex,
            chunkIndex = plan.chunkIndex,
            textHash = plan.textHash,
            fileName = fileName,
            mimeType = mimeType,
            rawText = plan.text,
            markedText = markedText,
            emotionSummary = emotionSummary,
            usedToolCall = usedToolCall,
            durationMs = durationMs,
            sizeBytes = dest.length(),
        )
        val old = loadManifest(bookId, profileKey)
        val key = entryKey(plan.sectionIndex, plan.chunkIndex, plan.textHash)
        val updated = old.copy(
            bookId = bookId,
            bookTitle = bookTitle.ifBlank { old.bookTitle },
            ttsModelName = ttsModelName.ifBlank { old.ttsModelName },
            skillName = skillName,
            entries = old.entries + (key to meta),
        )
        saveManifest(bookId, profileKey, updated)
        return dest to meta
    }

    @Synchronized
    fun deleteChunk(bookId: String, profileKey: String, plan: TtsChunkPlan) {
        val key = entryKey(plan.sectionIndex, plan.chunkIndex, plan.textHash)
        val old = loadManifest(bookId, profileKey)
        val meta = old.entries[key]
        if (meta != null) {
            File(profileDir(bookId, profileKey), meta.fileName).delete()
            saveManifest(bookId, profileKey, old.copy(entries = old.entries - key))
        }
    }

    @Synchronized
    fun listCachedChunkIndices(bookId: String, profileKey: String, plans: List<TtsChunkPlan>): Set<Int> {
        if (plans.isEmpty()) return emptySet()
        val dir = profileDir(bookId, profileKey)
        val manifest = loadManifest(bookId, profileKey)
        val result = mutableSetOf<Int>()
        for (plan in plans) {
            val meta = manifest.entries[entryKey(plan.sectionIndex, plan.chunkIndex, plan.textHash)] ?: continue
            val f = File(dir, meta.fileName)
            if (f.isFile && f.length() > 0L) result.add(plan.chunkIndex)
        }
        return result
    }

    @Synchronized
    fun bookCacheStats(bookId: String): Pair<Int, Long> {
        val safeBook = bookId.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "default" }
        val bookDir = File(baseDir, safeBook)
        if (!bookDir.isDirectory) return 0 to 0L
        var count = 0
        var bytes = 0L
        bookDir.walkTopDown().forEach { f ->
            if (f.isFile && f.name != "manifest.json" && !f.name.endsWith(".tmp")) {
                count++
                bytes += f.length()
            }
        }
        return count to bytes
    }

    @Synchronized
    fun clearBookCache(bookId: String) {
        val safeBook = safeKeySegment(bookId)
        val prefix = "$safeBook::"
        manifestCache.keys.removeAll { it.startsWith(prefix) }
        markupManifestCache.keys.removeAll { it.startsWith(prefix) }
        File(baseDir, safeBook).deleteRecursively()
    }

    companion object {
        private const val SHORT_KEY_BYTE_COUNT = 6

        fun computeProfileKey(
            ttsModelId: String,
            voiceId: String,
            skillContent: String,
            useSkillMarkup: Boolean,
        ): String {
            val skillHash = if (useSkillMarkup && skillContent.isNotBlank()) {
                BookTtsChunker.sha256Short(skillContent)
            } else {
                "raw"
            }
            val seed = "${ttsModelId.trim()}|${voiceId.trim()}|$skillHash|$useSkillMarkup"
            val digest = MessageDigest.getInstance("SHA-256").digest(seed.toByteArray(Charsets.UTF_8))
            return digest.take(SHORT_KEY_BYTE_COUNT).joinToString("") { "%02x".format(it) }
        }

        /**
         * Voice-independent cache key for LLM speech markup: changing only the voice while
         * keeping the same TTS model and skill reuses cached markup without re-calling the LLM.
         */
        fun computeMarkupKey(
            ttsModelId: String,
            skillContent: String,
            useSkillMarkup: Boolean,
        ): String {
            val skillHash = if (useSkillMarkup && skillContent.isNotBlank()) {
                BookTtsChunker.sha256Short(skillContent)
            } else {
                "raw"
            }
            val seed = "markup|${ttsModelId.trim()}|$skillHash|$useSkillMarkup"
            val digest = MessageDigest.getInstance("SHA-256").digest(seed.toByteArray(Charsets.UTF_8))
            return digest.take(SHORT_KEY_BYTE_COUNT).joinToString("") { "%02x".format(it) }
        }
    }
}
