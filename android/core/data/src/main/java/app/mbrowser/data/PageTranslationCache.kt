package app.mbrowser.data

import app.mbrowser.rust.ImageOverlayBlockDto
import app.mbrowser.rust.RustBridge
import app.mbrowser.rust.TextBlockInputDto
import app.mbrowser.rust.TranslatedBlockResultDto
import app.mbrowser.engine.translation.CachedImageText
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

class PageTranslationCache(
    private val readDisk: (String, String) -> ByteArray = RustBridge::cacheGet,
    private val writeDisk: (String, String, String, ByteArray) -> Unit = RustBridge::cachePut,
) {
    class PageKey(
        val host: String,
        val digest: String,
        val privateTabId: String?,
        val generation: Long,
        internal val hostGeneration: Long = 0L,
        internal val globalClearGeneration: Long = 0L,
    )

    class TextPlan(
        val blocks: List<TextBlockInputDto>,
        val cached: List<TranslatedBlockResultDto>,
        val cachedNoOp: Boolean,
        val snapshot: TextSnapshot,
        val history: List<TextSnapshot>,
    ) {
        val missing: List<TextBlockInputDto>
            get() {
                if (cachedNoOp) return emptyList()
                val cachedIds = cached.mapTo(hashSetOf()) { it.id }
                return blocks.filterNot { it.id in cachedIds }
            }
    }

    @Serializable
    data class TextSnapshot(
        val fingerprint: String,
        val blocks: List<CachedBlock>,
        val needsNoTranslation: Boolean = false,
    )

    @Serializable
    data class CachedBlock(val hash: String, val translation: String?)

    private data class PrivateEntry(val tabId: String, val host: String, val bytes: ByteArray)

    private val privateLock = Any()
    private val privateEntries = LinkedHashMap<String, PrivateEntry>(16, 0.75f, true)
    private var privateBytes = 0
    private val globalClearGeneration = AtomicLong(0L)
    private val hostGenerations = ConcurrentHashMap<String, AtomicLong>()
    private val privateTabGenerations = ConcurrentHashMap<String, AtomicLong>()

    fun pageKey(
        profileId: String,
        host: String,
        sourceUrl: String,
        language: String,
        privateTabId: String? = null,
    ): PageKey = PageKey(
        host = host,
        digest = sha256(profileId, sourceUrl.substringBefore('#'), language, privateTabId.orEmpty()),
        privateTabId = privateTabId,
        generation = if (privateTabId != null) tabGen(privateTabId).get() else 0L,
        hostGeneration = hostGen(host).get(),
        globalClearGeneration = globalClearGeneration.get(),
    )

    fun lookupText(page: PageKey, blocks: List<TextBlockInputDto>): TextPlan {
        val hashes = blocks.map { sha256(it.text) }
        val fingerprint = sha256(hashes.joinToString(""))
        val history = read(page, "text")?.let {
            runCatching { RustBridge.json.decodeFromString<List<TextSnapshot>>(it.decodeToString()) }.getOrNull()
        }.orEmpty()
        val exact = history.firstOrNull { it.fingerprint == fingerprint && it.blocks.size == blocks.size }
        val reused = if (exact != null) {
            blocks.zip(exact.blocks).mapNotNull { (block, saved) ->
                saved.translation?.let { TranslatedBlockResultDto(block.id, it) }
            }
        } else {
            // A repeated phrase can have different translations in different parts of a page.
            val unambiguous = history.flatMap { it.blocks }.groupBy { it.hash }.mapValues { (_, matches) ->
                matches.mapNotNull { it.translation }.distinct().singleOrNull()
            }
            blocks.zip(hashes).mapNotNull { (block, hash) ->
                unambiguous[hash]?.let { TranslatedBlockResultDto(block.id, it) }
            }
        }
        return TextPlan(
            blocks, reused, exact?.needsNoTranslation == true,
            TextSnapshot(fingerprint, hashes.map { CachedBlock(it, null) }), history,
        )
    }

    fun storeText(
        page: PageKey,
        plan: TextPlan,
        translated: List<TranslatedBlockResultDto>,
        needsNoTranslation: Boolean = false,
    ) {
        val byId = (plan.cached + translated).associate { it.id to it.translatedText.trim() }
        val snapshot = plan.snapshot.copy(
            blocks = plan.blocks.zip(plan.snapshot.blocks).map { (block, source) ->
                source.copy(translation = byId[block.id]?.takeIf(String::isNotBlank))
            },
            needsNoTranslation = needsNoTranslation,
        )
        if (needsNoTranslation || snapshot.blocks.any { it.translation != null }) {
            val history = (listOf(snapshot) + plan.history.filterNot { it.fingerprint == snapshot.fingerprint }).take(3)
            val encoded = RustBridge.json.encodeToString(history).encodeToByteArray()
            write(page, "text", if (encoded.size <= MAX_ENTRY_BYTES) encoded else {
                RustBridge.json.encodeToString(listOf(snapshot)).encodeToByteArray()
            })
        }
    }

    fun imageScope(
        profileId: String,
        language: String,
        privateTabId: String? = null,
        host: String = IMAGE_HOST,
    ): PageKey = pageKey(profileId, host.ifBlank { IMAGE_HOST }, "image-translations", language, privateTabId)

    fun imageKey(mode: TranslationMode, bytes: ByteArray, alt: String, size: Int, quality: Int): String {
        val description = if (mode == TranslationMode.MODE_B_TEXT_AND_BLOCKS) alt else ""
        return sha256(mode.name, sha256(content = bytes), description, size.toString(), quality.toString())
    }

    fun urlRenderKey(imageUrl: String, composition: String): String =
        sha256("translation-url-render-v1", imageUrl.substringBefore('#'), composition)

    fun lookupOverlay(page: PageKey, key: String): List<ImageOverlayBlockDto>? =
        read(page, "overlay:$key")?.let {
            runCatching { RustBridge.json.decodeFromString<List<ImageOverlayBlockDto>>(it.decodeToString()) }.getOrNull()
        }

    fun storeOverlay(page: PageKey, key: String, blocks: List<ImageOverlayBlockDto>) {
        write(page, "overlay:$key", RustBridge.json.encodeToString(blocks).encodeToByteArray())
    }

    fun lookupRedraw(page: PageKey, key: String): String? =
        read(page, "redraw:$key")?.decodeToString()?.takeIf { it.startsWith("data:image/") }

    fun lookupBatch(scope: PageKey, identity: String): List<String>? =
        read(scope, "batch-v1:${sha256(identity)}")?.let { bytes ->
            runCatching { RustBridge.json.decodeFromString<List<String>>(bytes.decodeToString()) }.getOrNull()
        }

    fun storeBatch(scope: PageKey, identity: String, texts: List<String>) {
        write(scope, "batch-v1:${sha256(identity)}", RustBridge.json.encodeToString(texts).encodeToByteArray())
    }

    fun lookupOcr(scope: PageKey, identity: String): List<CachedImageText>? =
        read(scope, "ocr-v1:${sha256(identity)}")?.let { bytes ->
            runCatching { RustBridge.json.decodeFromString<List<CachedImageText>>(bytes.decodeToString()) }.getOrNull()
        }

    fun storeOcr(scope: PageKey, identity: String, regions: List<CachedImageText>) =
        write(scope, "ocr-v1:${sha256(identity)}", RustBridge.json.encodeToString(regions).encodeToByteArray())

    fun renderKey(original: ByteArray, composition: String): String =
        sha256("translation-render-v1", sha256(content = original), composition)

    fun storeRedraw(page: PageKey, key: String, dataUrl: String) {
        if (dataUrl.startsWith("data:image/")) write(page, "redraw:$key", dataUrl.encodeToByteArray())
    }

    fun clear(host: String? = null, clearDisk: () -> Unit) {
        if (host == null) {
            globalClearGeneration.incrementAndGet()
        } else {
            hostGen(host).incrementAndGet()
        }
        synchronized(privateLock) {
            privateEntries.entries.removeAll { (_, entry) ->
                (host == null || entry.host == host).also { if (it) privateBytes -= entry.bytes.size }
            }
        }
        clearDisk()
    }

    fun closePrivateTab(tabId: String) {
        // Bump only this tab's generation so other open private tabs keep their caches and in-flight writes.
        tabGen(tabId).incrementAndGet()
        synchronized(privateLock) {
            privateEntries.entries.removeAll { (_, entry) ->
                (entry.tabId == tabId).also { if (it) privateBytes -= entry.bytes.size }
            }
        }
    }

    private fun tabGen(tabId: String): AtomicLong =
        privateTabGenerations.computeIfAbsent(tabId) { AtomicLong(0L) }

    private fun hostGen(host: String): AtomicLong =
        hostGenerations.computeIfAbsent(host) { AtomicLong(0L) }

    private fun isKeyCurrent(page: PageKey): Boolean {
        if (page.globalClearGeneration != globalClearGeneration.get()) return false
        if (page.hostGeneration != hostGen(page.host).get()) return false
        val tabId = page.privateTabId
        return tabId == null || page.generation == tabGen(tabId).get()
    }

    private fun read(page: PageKey, suffix: String): ByteArray? {
        if (!isKeyCurrent(page)) return null
        val key = "translation:v1:${page.digest}:$suffix"
        val data = if (page.privateTabId != null) {
            synchronized(privateLock) {
                if (!isKeyCurrent(page)) null else privateEntries[key]?.bytes
            }
        } else {
            val diskBytes = readDisk(page.host, key)
            if (isKeyCurrent(page)) diskBytes else null
        }
        return data?.takeIf(ByteArray::isNotEmpty)
    }

    private fun write(page: PageKey, suffix: String, bytes: ByteArray) {
        if (!isKeyCurrent(page) || bytes.size > MAX_ENTRY_BYTES) return
        val key = "translation:v1:${page.digest}:$suffix"
        val tabId = page.privateTabId
        if (tabId == null) {
            // Run blocking JNI disk I/O outside any lock.
            writeDisk(page.host, key, "page_translation", bytes)
            return
        }
        synchronized(privateLock) {
            if (!isKeyCurrent(page)) return
            privateBytes -= privateEntries.put(key, PrivateEntry(tabId, page.host, bytes))?.bytes?.size ?: 0
            privateBytes += bytes.size
            while (privateBytes > MAX_PRIVATE_BYTES || privateEntries.size > MAX_PRIVATE_ENTRIES) {
                val oldest = privateEntries.entries.iterator()
                privateBytes -= oldest.next().value.bytes.size
                oldest.remove()
            }
        }
    }

    private companion object {
        const val IMAGE_HOST = "image-translations"
        const val MAX_ENTRY_BYTES = 16 * 1024 * 1024
        const val MAX_PRIVATE_BYTES = 24 * 1024 * 1024
        const val MAX_PRIVATE_ENTRIES = 64

        fun sha256(vararg fields: String, content: ByteArray? = null): String {
            val digest = MessageDigest.getInstance("SHA-256")
            for (field in fields) {
                val bytes = field.encodeToByteArray()
                digest.update(bytes.size.toString().encodeToByteArray())
                digest.update(0.toByte())
                digest.update(bytes)
            }
            content?.let(digest::update)
            return digest.digest().joinToString("") { byte ->
                val value = byte.toInt() and BYTE_MASK
                "${HEX_DIGITS[value ushr HEX_HIGH_NIBBLE_SHIFT]}${HEX_DIGITS[value and HEX_LOW_NIBBLE_MASK]}"
            }
        }

        private const val HEX_DIGITS = "0123456789abcdef"
        private const val BYTE_MASK = 0xff
        private const val HEX_HIGH_NIBBLE_SHIFT = 4
        private const val HEX_LOW_NIBBLE_MASK = 0xf
    }
}
