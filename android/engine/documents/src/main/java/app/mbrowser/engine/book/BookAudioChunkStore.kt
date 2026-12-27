package app.mbrowser.engine.book

import app.mbrowser.engine.writeBytesAtomically
import app.mbrowser.engine.writeTextAtomically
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

    private fun safeKeySegment(value: String): String {
        val cleaned = value
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .replace(Regex("\\.{2,}"), "_")
            .trim('.')
        return if (cleaned.isBlank() || cleaned == "." || cleaned == "..") "default" else cleaned
    }

    private fun resolveSafeChild(parent: File, segment: String): File {
        val parentCanon = parent.canonicalFile
        val child = File(parentCanon, segment)
        val childCanon = child.canonicalFile
        require(
            childCanon.toPath().startsWith(parentCanon.toPath()) && childCanon != parentCanon,
        ) { "Unsafe cache path segment rejected" }
        return childCanon
    }

    private fun isSafeLeafFileName(name: String): Boolean =
        name.isNotBlank() &&
            name != "." &&
            name != ".." &&
            ".." !in name &&
            '/' !in name &&
            '\\' !in name &&
            SAFE_LEAF_NAME_REGEX.matches(name)

    private fun safeExtension(fileExtension: String): String {
        val cleaned = fileExtension.trim().lowercase(Locale.ROOT)
        return if (SAFE_EXT_REGEX.matches(cleaned)) cleaned else "mp3"
    }

    private fun cacheCompositeKey(bookId: String, key: String): String =
        "${safeKeySegment(bookId)}::${safeKeySegment(key)}"

    private fun profileDir(bookId: String, profileKey: String): File {
        val bookDir = resolveSafeChild(baseDir, safeKeySegment(bookId))
        return resolveSafeChild(bookDir, safeKeySegment(profileKey)).apply { mkdirs() }
    }

    private fun manifestFile(bookId: String, profileKey: String): File =
        File(profileDir(bookId, profileKey), "manifest.json")

    private fun markupDir(bookId: String, markupKey: String): File {
        val bookDir = resolveSafeChild(baseDir, safeKeySegment(bookId))
        return resolveSafeChild(bookDir, "markup_${safeKeySegment(markupKey)}").apply { mkdirs() }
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
        writeTextAtomically(file, json.encodeToString(manifest), Charsets.UTF_8)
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
        writeTextAtomically(file, json.encodeToString(manifest), Charsets.UTF_8)
        manifestCache[cacheCompositeKey(bookId, profileKey)] = manifest
    }

    @Synchronized
    fun getChunkFile(bookId: String, profileKey: String, plan: TtsChunkPlan): Pair<File, SavedAudioChunkMeta>? {
        val manifest = loadManifest(bookId, profileKey)
        val meta = manifest.entries[entryKey(plan.sectionIndex, plan.chunkIndex, plan.textHash)] ?: return null
        if (!isSafeLeafFileName(meta.fileName)) return null
        val file = resolveSafeChild(profileDir(bookId, profileKey), meta.fileName)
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
        val cleanExt = safeExtension(fileExtension)
        val fileName = String.format(
            Locale.US,
            "s%04d_c%04d_%s.%s",
            plan.sectionIndex,
            plan.chunkIndex,
            plan.textHash.take(8),
            cleanExt,
        )
        val dest = resolveSafeChild(dir, fileName)
        writeBytesAtomically(dest, audioBytes)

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
            if (isSafeLeafFileName(meta.fileName)) {
                resolveSafeChild(profileDir(bookId, profileKey), meta.fileName).delete()
            }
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
            val meta = manifest.entries[entryKey(plan.sectionIndex, plan.chunkIndex, plan.textHash)]
            if (meta != null && isSafeLeafFileName(meta.fileName)) {
                val f = resolveSafeChild(dir, meta.fileName)
                if (f.isFile && f.length() > 0L) result.add(plan.chunkIndex)
            }
        }
        return result
    }

    @Synchronized
    fun bookCacheStats(bookId: String): Pair<Int, Long> {
        val safeBook = safeKeySegment(bookId)
        val bookDir = resolveSafeChild(baseDir, safeBook)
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
        resolveSafeChild(baseDir, safeBook).deleteRecursively()
    }

    companion object {
        private const val SHORT_KEY_BYTE_COUNT = 6
        private val SAFE_LEAF_NAME_REGEX = Regex("^[a-zA-Z0-9._-]{1,128}$")
        private val SAFE_EXT_REGEX = Regex("^[a-zA-Z0-9]{1,8}$")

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
