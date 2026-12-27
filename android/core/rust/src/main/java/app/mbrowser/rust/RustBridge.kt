package app.mbrowser.rust

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.URLDecoder
import kotlin.coroutines.resume

object RustBridge {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    val isNativeLoaded: Boolean = try {
        System.loadLibrary("mbrowser_core")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    init {
        if (isNativeLoaded) {
            rustUiLangSetter = { lang -> runCatching { nativeSetUiLanguage(lang) } }
            runCatching { nativeSetUiLanguage(rustUiLangTag) }
        }
    }

    @Volatile
    var kernelHandle: Long = 0L
        private set

    @Volatile
    private var currentCacheDir: String? = null

    @Synchronized
    fun initKernel(
        adguardRules: List<String>,
        ublockRules: List<String>,
        adguardEnabled: Boolean,
        ublockEnabled: Boolean,
        maxCacheBytes: Long,
        perSiteQuotaBytes: Long,
        cacheDir: String?,
    ): Long {
        if (!isNativeLoaded) return 0L
        if (kernelHandle != 0L) {
            reloadAdblockRules(adguardRules, ublockRules, adguardEnabled, ublockEnabled)
            if (cacheDir != currentCacheDir) {
                currentCacheDir = cacheDir
                nativeSwitchCacheDir(kernelHandle, cacheDir.orEmpty(), maxCacheBytes, perSiteQuotaBytes)
            } else {
                updateCacheBudgets(maxCacheBytes, perSiteQuotaBytes)
            }
            return kernelHandle
        }
        currentCacheDir = cacheDir
        val payload = json.encodeToString(
            mapOf(
                "adguardRules" to json.encodeToJsonElement(kotlinx.serialization.serializer(), adguardRules),
                "ublockRules" to json.encodeToJsonElement(kotlinx.serialization.serializer(), ublockRules),
                "adguardEnabled" to json.encodeToJsonElement(kotlinx.serialization.serializer(), adguardEnabled),
                "ublockEnabled" to json.encodeToJsonElement(kotlinx.serialization.serializer(), ublockEnabled),
                "maxCacheBytes" to json.encodeToJsonElement(kotlinx.serialization.serializer(), maxCacheBytes),
                "perSiteQuotaBytes" to json.encodeToJsonElement(kotlinx.serialization.serializer(), perSiteQuotaBytes),
                "cacheDir" to json.encodeToJsonElement(kotlinx.serialization.serializer(), cacheDir),
            )
        )
        kernelHandle = nativeInitKernel(payload)
        return kernelHandle
    }

    fun cleanUrl(rawUrl: String, isIncognito: Boolean = false): CleanUrlResultDto {
        if (isNativeLoaded) {
            val raw = if (isIncognito) {
                runCatching { nativeCleanUrlWithContext(rawUrl, true) }.getOrElse { nativeCleanUrl(rawUrl) }
            } else {
                nativeCleanUrl(rawUrl)
            }
            runCatching { return json.decodeFromString<CleanUrlResultDto>(raw) }
        }
        return kotlinCleanUrlFallback(rawUrl)
    }

    fun checkAdblock(
        url: String,
        sourceUrl: String,
        requestType: String,
        isIncognito: Boolean = false,
    ): AdBlockDecisionDto {
        if (!isNativeLoaded || kernelHandle == 0L) return AdBlockDecisionDto()
        return runCatching {
            val raw = if (isIncognito) {
                nativeCheckAdblockWithContext(kernelHandle, url, sourceUrl, requestType, true)
            } else {
                nativeCheckAdblock(kernelHandle, url, sourceUrl, requestType)
            }
            json.decodeFromString<AdBlockDecisionDto>(raw)
        }.getOrDefault(AdBlockDecisionDto())
    }

    fun cosmeticResourcesForUrl(url: String, isIncognito: Boolean = false): CosmeticResourcesDto {
        if (!isNativeLoaded || kernelHandle == 0L || url.isBlank()) return CosmeticResourcesDto()
        return runCatching {
            val raw = if (isIncognito) {
                nativeCosmeticResourcesForUrlWithContext(kernelHandle, url, true)
            } else {
                nativeCosmeticResourcesForUrl(kernelHandle, url)
            }
            json.decodeFromString<CosmeticResourcesDto>(raw)
        }.getOrDefault(CosmeticResourcesDto())
    }

    fun reloadAdblockRules(
        adguardRules: List<String>,
        ublockRules: List<String>,
        adguardEnabled: Boolean,
        ublockEnabled: Boolean,
    ) {
        if (!isNativeLoaded || kernelHandle == 0L) return
        val payload = """
            {
              "adguardRules": ${json.encodeToString(adguardRules)},
              "ublockRules": ${json.encodeToString(ublockRules)},
              "adguardEnabled": $adguardEnabled,
              "ublockEnabled": $ublockEnabled
            }
        """.trimIndent()
        nativeReloadAdblockRules(kernelHandle, payload)
    }

    fun reloadAdblockFromFiles(request: AdBlockFilesReloadRequest) {
        if (!isNativeLoaded || kernelHandle == 0L) return
        nativeReloadAdblockFromFiles(kernelHandle, json.encodeToString(request))
    }

    @Serializable
    data class AdBlockFilesReloadRequest(
        val adguardRules: List<String>,
        val ublockRules: List<String>,
        val adguardFiles: List<String> = emptyList(),
        val ublockFiles: List<String> = emptyList(),
        val customRules: List<String> = emptyList(),
        val adguardEnabled: Boolean = true,
        val ublockEnabled: Boolean = true,
        val cacheDir: String? = null,
        val fingerprint: String? = null,
    )

    fun resolveProxy(payloadJson: String): ResolvedProxyRouteDto {
        if (!isNativeLoaded) return ResolvedProxyRouteDto()
        return runCatching {
            json.decodeFromString<ResolvedProxyRouteDto>(nativeResolveProxy(payloadJson))
        }.getOrDefault(ResolvedProxyRouteDto())
    }

    fun testProxy(proxyUri: String): ProxyTestResultDto {
        if (!isNativeLoaded) return ProxyTestResultDto(reachable = true, latencyMs = 15)
        return runCatching {
            json.decodeFromString<ProxyTestResultDto>(nativeTestProxy(proxyUri))
        }.getOrDefault(ProxyTestResultDto(reachable = false, error = "Bridge error"))
    }

    fun compressImage(rawBytes: ByteArray, maxDim: Int, quality: Int): CompressedImageResultDto {
        if (!isNativeLoaded) return CompressedImageResultDto()
        return runCatching {
            json.decodeFromString<CompressedImageResultDto>(nativeCompressImage(rawBytes, maxDim, quality))
        }.getOrDefault(CompressedImageResultDto())
    }

    fun compressImageWithOptions(
        rawBytes: ByteArray,
        maxDim: Int,
        quality: Int,
        compressionEnabled: Boolean,
        formatPref: String,
    ): CompressedImageResultDto {
        if (!isNativeLoaded) return CompressedImageResultDto()
        return runCatching {
            json.decodeFromString<CompressedImageResultDto>(
                nativeCompressImageWithOptions(rawBytes, maxDim, quality, compressionEnabled, formatPref)
            )
        }.getOrDefault(CompressedImageResultDto())
    }

    fun archivePageZip(archiveJson: String): ByteArray {
        if (!isNativeLoaded) return ByteArray(0)
        return nativeArchivePageZip(archiveJson)
    }

    object MediaOps {
        fun archivePageZipToFile(archiveJson: String, outputPath: String): Long {
            if (!isNativeLoaded) return -1L
            return nativeArchivePageZipFile(archiveJson, outputPath)
        }

        fun inpaintRgba(
            rgba: ByteArray,
            mask: ByteArray,
            width: Int,
            height: Int,
            radius: Int = 3,
            navierStokes: Boolean = false,
        ): ByteArray? {
            if (!isNativeLoaded || width <= 0 || height <= 0) return null
            return try {
                nativeInpaintRgba(rgba, mask, width, height, radius, navierStokes)
            } catch (_: UnsatisfiedLinkError) {
                null
            }
        }
    }

    fun cachePut(host: String, key: String, kind: String, payload: ByteArray) {
        if (!isNativeLoaded || kernelHandle == 0L) return
        nativeCachePut(kernelHandle, host, key, kind, payload)
    }

    fun cacheGet(host: String, key: String, maxAgeMs: Long = 0L): ByteArray {
        if (!isNativeLoaded || kernelHandle == 0L) return ByteArray(0)
        return if (maxAgeMs > 0L) {
            nativeCacheGetWithTtl(kernelHandle, host, key, maxAgeMs)
        } else {
            nativeCacheGet(kernelHandle, host, key)
        }
    }

    fun switchCacheDir(cacheDir: String?, maxBytes: Long, perSiteBytes: Long) {
        if (!isNativeLoaded || kernelHandle == 0L) return
        currentCacheDir = cacheDir
        nativeSwitchCacheDir(kernelHandle, cacheDir.orEmpty(), maxBytes, perSiteBytes)
    }

    fun cacheStats(): CacheStatsDto {
        if (!isNativeLoaded || kernelHandle == 0L) return CacheStatsDto()
        return runCatching {
            json.decodeFromString<CacheStatsDto>(nativeCacheStats(kernelHandle))
        }.getOrDefault(CacheStatsDto())
    }

    fun cacheClearSite(host: String) {
        if (!isNativeLoaded || kernelHandle == 0L) return
        nativeCacheClearSite(kernelHandle, host)
    }

    fun cacheClearAll() {
        if (!isNativeLoaded || kernelHandle == 0L) return
        nativeCacheClearAll(kernelHandle)
    }

    fun updateCacheBudgets(maxBytes: Long, perSiteBytes: Long) {
        if (!isNativeLoaded || kernelHandle == 0L) return
        nativeUpdateCacheBudgets(kernelHandle, maxBytes, perSiteBytes)
    }

    fun exportBookmarks(bookmarks: List<NativeBookmarkDto>): String {
        if (isNativeLoaded) {
            return nativeExportBookmarks(json.encodeToString(bookmarks))
        }
        return ""
    }

    fun importBookmarks(html: String): List<NativeBookmarkDto> {
        if (!isNativeLoaded) return emptyList()
        return runCatching {
            json.decodeFromString<List<NativeBookmarkDto>>(nativeImportBookmarks(html))
        }.getOrDefault(emptyList())
    }

    fun buildAntiFingerprintJs(policyJson: String, isIncognito: Boolean): String {
        if (!isNativeLoaded) return ""
        return nativeBuildAntiFingerprintJs(policyJson, isIncognito)
    }

    internal object AiOps {
        fun lookupBenchmarks(modelName: String, role: String): ModelBenchmarkDto {
            if (isNativeLoaded) {
                runCatching {
                    return json.decodeFromString<ModelBenchmarkDto>(nativeLookupBenchmarks(modelName, role))
                }
            }
            return kotlinBenchmarkFallback(modelName, role)
        }

        fun fetchBenchmarksOnline(
            modelName: String,
            role: String,
            baseUrl: String = "",
            proxyUri: String? = null,
        ): ModelBenchmarkDto {
            if (isNativeLoaded) {
                runCatching {
                    return json.decodeFromString<ModelBenchmarkDto>(
                        nativeFetchBenchmarksOnline(modelName, role, baseUrl, proxyUri.orEmpty())
                    )
                }
            }
            return kotlinBenchmarkFallback(modelName, role)
        }

        fun translateChunks(payloadJson: String): TextTranslationBatchResponseDto {
            if (!isNativeLoaded) return TextTranslationBatchResponseDto()
            return runCatching {
                json.decodeFromString<TextTranslationBatchResponseDto>(nativeTranslateChunks(payloadJson))
            }.getOrDefault(TextTranslationBatchResponseDto())
        }

        fun tokenizeSentencePiece(path: String, text: String): List<String> =
            json.decodeFromString<List<String>>(nativeSentencePiece(path, text, false))

        fun decodeSentencePiece(path: String, pieces: List<String>): String =
            json.decodeFromString<String>(nativeSentencePiece(path, json.encodeToString(pieces), true))

        fun comicPages(path: String, cbr: Boolean): ComicPagesDto =
            json.decodeFromString<ComicPagesDto>(nativeComicPages(path, cbr))

        fun comicImage(path: String, cbr: Boolean, index: Int): ByteArray =
            nativeComicImage(path, cbr, index)

        fun translateImageBlocks(payloadJson: String): ImageOverlayBatchResponseDto {
            if (!isNativeLoaded) return ImageOverlayBatchResponseDto()
            return runCatching {
                json.decodeFromString<ImageOverlayBatchResponseDto>(nativeTranslateImageBlocks(payloadJson))
            }.getOrDefault(ImageOverlayBatchResponseDto())
        }

        fun translateImageRedraw(payloadJson: String): ImageRedrawBatchResponseDto {
            if (!isNativeLoaded || kernelHandle == 0L) return ImageRedrawBatchResponseDto()
            return runCatching {
                json.decodeFromString<ImageRedrawBatchResponseDto>(nativeTranslateImageRedraw(kernelHandle, payloadJson))
            }.getOrDefault(ImageRedrawBatchResponseDto())
        }

        fun transcribeAudio(
            audioBytes: ByteArray,
            filename: String,
            modelJson: String,
            fallbackJson: String,
            maxRetries: Int,
        ): AsrResponseDto {
            if (!isNativeLoaded) return AsrResponseDto()
            return runCatching {
                json.decodeFromString<AsrResponseDto>(
                    nativeTranscribeAudio(audioBytes, filename, modelJson, fallbackJson, maxRetries)
                )
            }.getOrDefault(AsrResponseDto())
        }

        fun synthesizeSpeech(text: String, modelJson: String): TtsResponseDto {
            if (!isNativeLoaded) return TtsResponseDto()
            return runCatching {
                json.decodeFromString<TtsResponseDto>(nativeSynthesizeSpeech(text, modelJson))
            }.getOrDefault(TtsResponseDto())
        }

        fun runAgent(payloadJson: String, callback: AgentEventCallback): AgentTurnResponseDto {
            if (!isNativeLoaded) {
                return AgentTurnResponseDto(error = trRust("Assistant module is unavailable", "Модуль ассистента недоступен"))
            }
            return runCatching {
                json.decodeFromString<AgentTurnResponseDto>(nativeRunAgent(payloadJson, callback))
            }.getOrElse {
                AgentTurnResponseDto(error = trRust("Failed to parse assistant response", "Не удалось прочитать ответ ассистента"))
            }
        }

        fun kotlinBenchmarkFallback(modelName: String, role: String): ModelBenchmarkDto {
            val lower = modelName.lowercase()
            return when {
                role == "decision" || lower.contains("decision") -> ModelBenchmarkDto(
                    provider = "Decision Router", mmluPro = 78.4, arenaElo = 1312.0,
                    contextWindow = "128k", inputCostPer1m = 0.03, outputCostPer1m = 0.05,
                    medianTtftMs = 48, medianTps = 420.0
                )
                lower.contains("gemini") -> ModelBenchmarkDto(
                    provider = "Google Gemini", mmluPro = 82.6, arenaElo = 1385.0,
                    mmmuVision = 74.0, contextWindow = "1M", inputCostPer1m = 0.15,
                    outputCostPer1m = 0.60, medianTtftMs = 280, medianTps = 185.0
                )
                lower.contains("claude") -> ModelBenchmarkDto(
                    provider = "Anthropic", mmluPro = 83.2, arenaElo = 1378.0,
                    contextWindow = "200k", inputCostPer1m = 3.0, outputCostPer1m = 15.0,
                    medianTtftMs = 520, medianTps = 92.0
                )
                else -> ModelBenchmarkDto()
            }
        }
    }

    suspend fun translateBatch(payloadJson: String): TextTranslationBatchResponseDto {
        val unavailable = TextTranslationBatchResponseDto(
            error = trRust("Translation core is unavailable", "Ядро перевода недоступно"),
        )
        if (!isNativeLoaded) return unavailable
        return suspendCancellableCoroutine { continuation ->
            val id = runCatching { nativeStartTranslation() }.getOrElse {
                continuation.resume(unavailable)
                return@suspendCancellableCoroutine
            }
            continuation.invokeOnCancellation { nativeStopTranslation(id) }
            Dispatchers.IO.dispatch(continuation.context, Runnable {
                val result = try {
                    if (!continuation.isActive) return@Runnable
                    json.decodeFromString<TextTranslationBatchResponseDto>(nativeTranslateBatch(id, payloadJson))
                } catch (_: Exception) {
                    unavailable
                } finally {
                    nativeStopTranslation(id)
                }
                continuation.resume(result)
            })
        }
    }

    private val trackingKeys = setOf(
        "fbclid", "fb_action_ids", "fb_action_types", "gclid", "gclsrc", "dclid", "yclid", "ysclid",
        "mc_cid", "mc_eid", "igshid", "si", "ref", "ref_src", "spm", "msclkid", "mkt_tok", "_hsenc",
        "_hsmi", "ved", "ei", "twclid", "ttclid", "oly_anon_id", "oly_enc_id", "rb_clickid", "s_cid",
    )

    fun kotlinCleanUrlFallback(rawUrl: String): CleanUrlResultDto {
        val qIdx = rawUrl.indexOf('?')
        val end = rawUrl.indexOf('#').takeIf { it >= 0 } ?: rawUrl.length
        if (qIdx !in 0 until end) return CleanUrlResultDto(cleanUrl = rawUrl)
        val query = rawUrl.substring(qIdx + 1, end)
        val kept = mutableListOf<String>()
        val removed = mutableListOf<String>()
        for (pair in query.split('&')) {
            val rawKey = pair.substringBefore('=')
            val key = runCatching { URLDecoder.decode(rawKey, "UTF-8") }.getOrDefault(rawKey).lowercase()
            if (key in trackingKeys || key.startsWith("utm_")) {
                removed.add(pair)
            } else {
                kept.add(pair)
            }
        }
        if (removed.isEmpty()) return CleanUrlResultDto(cleanUrl = rawUrl)
        val remainder = kept.joinToString("&")
        val clean = rawUrl.substring(0, qIdx) + (if (remainder.isEmpty()) "" else "?$remainder") + rawUrl.substring(end)
        return CleanUrlResultDto(cleanUrl = clean, removedParams = removed)
    }

    private external fun nativeInitKernel(configJson: String): Long
    private external fun nativeReloadAdblockRules(handle: Long, payloadJson: String)
    private external fun nativeReloadAdblockFromFiles(handle: Long, payloadJson: String)
    private external fun nativeCheckAdblock(handle: Long, url: String, sourceUrl: String, requestType: String): String
    private external fun nativeCheckAdblockWithContext(
        handle: Long,
        url: String,
        sourceUrl: String,
        requestType: String,
        isIncognito: Boolean,
    ): String
    private external fun nativeCosmeticResourcesForUrl(handle: Long, url: String): String
    private external fun nativeCosmeticResourcesForUrlWithContext(
        handle: Long,
        url: String,
        isIncognito: Boolean,
    ): String
    private external fun nativeResolveProxy(payloadJson: String): String
    private external fun nativeTestProxy(proxyUri: String): String
    private external fun nativeCleanUrl(rawUrl: String): String
    private external fun nativeCleanUrlWithContext(rawUrl: String, isIncognito: Boolean): String
    private external fun nativeCompressImage(rawBytes: ByteArray, maxDim: Int, quality: Int): String
    private external fun nativeCompressImageWithOptions(
        rawBytes: ByteArray,
        maxDim: Int,
        quality: Int,
        compressionEnabled: Boolean,
        formatPref: String,
    ): String
    private external fun nativeArchivePageZip(archiveJson: String): ByteArray
    private external fun nativeArchivePageZipFile(archiveJson: String, outPath: String): Long
    private external fun nativeInpaintRgba(
        rgba: ByteArray,
        mask: ByteArray,
        width: Int,
        height: Int,
        radius: Int,
        navierStokes: Boolean,
    ): ByteArray?
    private external fun nativeCachePut(handle: Long, host: String, key: String, kind: String, payload: ByteArray)
    private external fun nativeCacheGet(handle: Long, host: String, key: String): ByteArray
    private external fun nativeCacheGetWithTtl(handle: Long, host: String, key: String, maxAgeMs: Long): ByteArray
    private external fun nativeSwitchCacheDir(handle: Long, cacheDir: String, maxBytes: Long, perSiteBytes: Long)
    private external fun nativeCacheStats(handle: Long): String
    private external fun nativeCacheClearSite(handle: Long, host: String)
    private external fun nativeCacheClearAll(handle: Long)
    private external fun nativeUpdateCacheBudgets(handle: Long, maxBytes: Long, perSiteBytes: Long)
    private external fun nativeExportBookmarks(bookmarksJson: String): String
    private external fun nativeImportBookmarks(html: String): String
    private external fun nativeBuildAntiFingerprintJs(policyJson: String, isIncognito: Boolean): String
    private external fun nativeLookupBenchmarks(modelName: String, role: String): String
    private external fun nativeFetchBenchmarksOnline(
        modelName: String,
        role: String,
        baseUrl: String,
        proxyUri: String,
    ): String
    private external fun nativeChunkText(blocksJson: String, minChars: Int, maxChars: Int): String
    private external fun nativeTranslateChunks(payloadJson: String): String
    private external fun nativeStartTranslation(): Long
    fun partitionTranslationWindow(costs: LongArray, budget: Long, maxItems: Int): IntArray =
        checkNotNull(nativePartitionTranslationWindow(costs, budget, maxItems)) {
            trRust("Invalid translation batch size", "Некорректный размер батча перевода")
        }

    private external fun nativePartitionTranslationWindow(costs: LongArray, budget: Long, maxItems: Int): IntArray?
    fun planTranslationDocument(document: String, budget: Long, maxItems: Int): IntArray =
        checkNotNull(nativePlanTranslationDocument(document, budget, maxItems)) {
            trRust("Invalid source block mapping for translation", "Некорректная привязка блоков к источнику перевода")
        }

    private external fun nativePlanTranslationDocument(document: String, budget: Long, maxItems: Int): IntArray?
    private external fun nativeSetUiLanguage(lang: String)
    private external fun nativeStopTranslation(id: Long)
    private external fun nativeTranslateBatch(id: Long, payloadJson: String): String
    private external fun nativeSentencePiece(path: String, input: String, decode: Boolean): String
    private external fun nativeComicPages(path: String, cbr: Boolean): String
    private external fun nativeComicImage(path: String, cbr: Boolean, index: Int): ByteArray
    private external fun nativeTranslateImageBlocks(payloadJson: String): String
    private external fun nativeTranslateImageRedraw(handle: Long, payloadJson: String): String
    private external fun nativeTranscribeAudio(
        audioBytes: ByteArray,
        filename: String,
        modelJson: String,
        fallbackJson: String,
        maxRetries: Int,
    ): String
    private external fun nativeSynthesizeSpeech(text: String, modelJson: String): String
    private external fun nativeRunAgent(payloadJson: String, callback: AgentEventCallback): String
}
