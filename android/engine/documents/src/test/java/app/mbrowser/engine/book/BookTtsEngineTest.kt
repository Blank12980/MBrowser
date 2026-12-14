package app.mbrowser.engine.book

import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.PersistedProfileState
import app.mbrowser.data.TtsModelConfig
import app.mbrowser.data.TtsVoice
import app.mbrowser.data.pruneTtsVoices
import app.mbrowser.data.resolveEffectiveTtsVoice
import app.mbrowser.data.voicesForTtsModel
import app.mbrowser.engine.BookParagraph
import app.mbrowser.engine.DocumentSection
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking

class BookTtsEngineTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun chunkerMergesShortChapterTitleAndGroupsParagraphsWithinLimits() {
        val section = DocumentSection(
            title = "Глава 1. Начало",
            paragraphs = listOf(
                BookParagraph("Утро было тихим и прохладным."),
                BookParagraph("— Ты готов идти? — спросил он тихо."),
                BookParagraph("— Да, пора выходить, — ответила она, закрывая дверь."),
                BookParagraph("Они вышли на пустую улицу и направились к вокзалу мимо старых фонарей."),
            ),
        )

        val chunks = BookTtsChunker.chunkSection(section, sectionIndex = 0, minChars = 150, maxChars = 400)
        assertEquals(1, chunks.size)
        val first = chunks.first()
        assertTrue(first.text.startsWith("Глава 1. Начало."))
        assertTrue(first.text.contains("— Ты готов идти?"))
        assertEquals(0, first.startParagraphIndex)
        assertEquals(3, first.endParagraphIndex)
        assertEquals("", first.previousContext)
    }

    @Test
    fun sentenceSplitterIgnoresAbbreviationsInitialsAndDecimals() {
        val text = "Профессор А. С. Петров и д.ф.н. Иванов (т.е. авторы) измерили 3.14 м. Напр., см. стр. 12. Это конец первого предложения! А вот второе предложение?"
        val sentences = BookTtsChunker.splitSentences(text)
        assertEquals(3, sentences.size)
        assertTrue(sentences[0].startsWith("Профессор А. С. Петров"))
        assertTrue(sentences[0].endsWith("стр. 12."))
        assertEquals("Это конец первого предложения!", sentences[1])
        assertEquals("А вот второе предложение?", sentences[2])
    }

    @Test
    fun chunkerSplitsLongParagraphsAndLinksPreviousContext() {
        val longPara = (1..12).joinToString(" ") { idx ->
            "Предложение номер $idx содержит достаточно слов, чтобы проверить корректное разбиение длинного абзаца без обрыва на полуслове."
        }
        val section = DocumentSection(
            title = "Длинная глава",
            paragraphs = listOf(BookParagraph(longPara)),
        )

        val chunks = BookTtsChunker.chunkSection(section, sectionIndex = 2, minChars = 200, maxChars = 420)
        assertTrue(chunks.size >= 3)
        for (i in chunks.indices) {
            assertEquals(2, chunks[i].sectionIndex)
            assertEquals(i, chunks[i].chunkIndex)
            assertTrue("Chunk $i should not be tiny orphan", chunks[i].text.length >= 100)
            if (i > 0) {
                assertTrue(chunks[i].previousContext.isNotBlank())
            }
        }
        assertEquals(0, BookTtsChunker.findChunkForParagraph(chunks, 0))
    }

    @Test
    fun bookStateStorePersistsProgressBookmarksNotesAndExportsMarkdown() {
        val store = BookStateStore(temp.newFolder("book_state"))
        val bookId = computeBookId("novel.fb2", bookTitle = "Тестовая книга", totalChars = 12_345)
        val initial = store.load(bookId, "Тестовая книга")
        assertEquals(0, initial.lastSectionIndex)

        val updated = initial.copy(
            lastSectionIndex = 3,
            lastParagraphIndex = 14,
            lastScrollOffsetPx = 42,
            overallProgressFraction = 0.37f,
            bookmarks = listOf(
                BookBookmark("bm1", sectionIndex = 3, sectionTitle = "Глава 4", paragraphIndex = 14, excerpt = "Важный абзац"),
            ),
            notes = listOf(
                BookNote(
                    id = "n1",
                    sectionIndex = 3,
                    sectionTitle = "Глава 4",
                    paragraphIndex = 14,
                    quote = "Цитата из книги",
                    noteText = "Моя мысль к главе",
                    colorTag = "warning",
                ),
            ),
        )
        store.save(updated)

        val reloaded = store.load(bookId)
        assertEquals(3, reloaded.lastSectionIndex)
        assertEquals(14, reloaded.lastParagraphIndex)
        assertEquals(42, reloaded.lastScrollOffsetPx)
        assertEquals(0.37f, reloaded.overallProgressFraction, 0.001f)
        assertEquals(1, reloaded.bookmarks.size)
        assertEquals(1, reloaded.notes.size)
        assertEquals("Моя мысль к главе", reloaded.notes.first().noteText)

        val md = store.exportNotesAsMarkdown("Тестовая книга", listOf("Автор Один"), reloaded.notes)
        assertTrue(md.contains("# Тестовая книга"))
        assertTrue(md.contains("**Authors:** Автор Один"))
        assertTrue(md.contains("> Цитата из книги"))
        assertTrue(md.contains("Моя мысль к главе"))
    }

    @Test
    fun audioChunkStoreSavesAndSeparatesBySkillHash() {
        val store = BookAudioChunkStore(temp.newFolder("book_audio"))
        val plan = TtsChunkPlan(
            sectionIndex = 1,
            chunkIndex = 0,
            startParagraphIndex = 0,
            endParagraphIndex = 2,
            text = "Привет, мир!",
            previousContext = "",
            textHash = BookTtsChunker.sha256Short("Привет, мир!"),
        )
        val profA = BookAudioChunkStore.computeProfileKey("fish-s1", "voice1", "# Skill A", useSkillMarkup = true)
        val profB = BookAudioChunkStore.computeProfileKey("fish-s1", "voice1", "# Skill B", useSkillMarkup = true)
        assertNotEquals(profA, profB)

        val audioBytes = byteArrayOf(0x49, 0x44, 0x33, 0x03, 0x00, 0x11, 0x22)
        store.saveChunk(
            bookId = "book-1",
            profileKey = profA,
            bookTitle = "Книга",
            ttsModelName = "Fish Audio s1",
            skillName = "fish.md",
            plan = plan,
            audioBytes = audioBytes,
            fileExtension = "mp3",
            mimeType = "audio/mpeg",
            markedText = "(soft tone) Привет, мир!",
            emotionSummary = "Мягкий тон",
            usedToolCall = true,
        )

        val hit = store.getChunkFile("book-1", profA, plan)
        assertNotNull(hit)
        assertArrayEquals(audioBytes, hit!!.first.readBytes())
        assertEquals("(soft tone) Привет, мир!", hit.second.markedText)
        assertTrue(hit.second.usedToolCall)

        // Different skill hash must miss
        assertNull(store.getChunkFile("book-1", profB, plan))

        val (count, bytes) = store.bookCacheStats("book-1")
        assertEquals(1, count)
        assertEquals(audioBytes.size.toLong(), bytes)

        store.clearBookCache("book-1")
        assertNull(store.getChunkFile("book-1", profA, plan))
    }

    @Test
    fun llmSkillMarkupInvokesToolCallAndSynthesizesViaFishAudioEndpoint() {
        val capturedLlmBody = AtomicReference<String>("")
        val capturedTtsBody = AtomicReference<String>("")
        val capturedTtsModelHeader = AtomicReference<String>("")
        val fakeMp3 = byteArrayOf(0x49, 0x44, 0x33, 0x04, 0x01, 0x02, 0x03, 0x04)

        val serverPool = java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = serverPool
        server.createContext("/v1/chat/completions") { ex ->
            capturedLlmBody.set(ex.requestBody.bufferedReader(Charsets.UTF_8).use { it.readText() })
            val responseJson = """
                {
                  "id": "chatcmpl-test",
                  "choices": [{
                    "index": 0,
                    "message": {
                      "role": "assistant",
                      "content": null,
                      "tool_calls": [{
                        "id": "call_1",
                        "type": "function",
                        "function": {
                          "name": "synthesize_tts_chunk",
                          "arguments": "{\"marked_text\":\"(whispering) Тихо, сказал он. (sigh) Пойдём дальше.\",\"emotion_summary\":\"Шёпот и вздох\"}"
                        }
                      }]
                    }
                  }],
                  "usage": {"prompt_tokens": 120, "completion_tokens": 32, "total_tokens": 152}
                }
            """.trimIndent().toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, responseJson.size.toLong())
            ex.responseBody.use { it.write(responseJson) }
        }
        server.createContext("/v1/tts") { ex ->
            capturedTtsModelHeader.set(ex.requestHeaders.getFirst("model").orEmpty())
            capturedTtsBody.set(ex.requestBody.bufferedReader(Charsets.UTF_8).use { it.readText() })
            ex.responseHeaders.add("Content-Type", "audio/mpeg")
            ex.sendResponseHeaders(200, fakeMp3.size.toLong())
            ex.responseBody.use { it.write(fakeMp3) }
        }
        server.start()

        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val llmCfg = LlmEndpointConfig(
                providerName = "MockLLM",
                baseUrl = "$baseUrl/v1",
                apiKey = "llm-key",
                modelId = "gpt-4o-mini",
            )
            val ttsCfg = TtsEndpointConfig(
                providerName = "Fish Audio",
                baseUrl = baseUrl,
                apiKey = "fish-key",
                modelId = "s1",
                apiFormat = "fish_audio",
                voiceId = "ref-voice-42",
            )

            val result = BookTtsMarkupClient.prepareAndSynthesizeWithSkill(
                rawText = "Тихо, сказал он. Пойдём дальше.",
                previousContext = "Они остановились у входа.",
                skillMarkdown = "# Fish Skill\nИспользуй (whispering) и (sigh).",
                llmConfig = llmCfg,
                ttsConfig = ttsCfg,
            ).getOrThrow()

            assertTrue(result.usedToolCall)
            assertEquals("(whispering) Тихо, сказал он. (sigh) Пойдём дальше.", result.markedText)
            assertEquals("Шёпот и вздох", result.emotionSummary)
            assertArrayEquals(fakeMp3, result.audioResult.audioBytes)

            val llmReq = capturedLlmBody.get()
            assertTrue(llmReq.contains("Fish Skill"))
            assertTrue(llmReq.contains("synthesize_tts_chunk"))
            assertTrue(llmReq.contains("Они остановились у входа."))

            assertEquals("s1", capturedTtsModelHeader.get())
            val ttsReq = capturedTtsBody.get()
            assertTrue(ttsReq.contains("(whispering) Тихо, сказал он."))
            assertTrue(ttsReq.contains("ref-voice-42"))

            assertEquals(2, result.telemetryLogs.size)
            assertEquals("book_tts_markup", result.telemetryLogs[0].feature)
            assertEquals("synthesize_tts_chunk", result.telemetryLogs[0].calledTools.first().name)
            assertEquals("book_tts", result.telemetryLogs[1].feature)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun ttsVoiceSerializationFilteringAndPruning() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val voiceA = TtsVoice(
            id = "v-alex",
            name = "Алексей",
            description = "Спокойный баритон для нон-фикшна",
            voiceId = "fish-ref-001",
            supportedModelIds = listOf("tts-fish", "tts-openai", "llm-1"),
        )
        val voiceB = TtsVoice(
            id = "v-maria",
            name = "Мария",
            description = "Мягкий голос",
            voiceId = "alloy",
            supportedModelIds = listOf("tts-openai"),
        )
        val fishModel = AiModelConfig(
            id = "tts-fish",
            modelId = "s1",
            displayName = "Fish S1",
            apiKeyId = "k1",
            role = AiModelRole.TTS,
            ttsConfig = TtsModelConfig(defaultVoiceEntityId = "v-alex"),
        )
        val openAiTts = AiModelConfig(
            id = "tts-openai",
            modelId = "tts-1",
            displayName = "OpenAI TTS",
            apiKeyId = "k2",
            role = AiModelRole.TTS,
        )
        val llmModel = AiModelConfig(
            id = "llm-1",
            modelId = "gpt-4o",
            displayName = "GPT-4o",
            apiKeyId = "k2",
            role = AiModelRole.LLM,
        )

        val state = PersistedProfileState(
            aiModels = listOf(fishModel, openAiTts, llmModel),
            ttsVoices = listOf(voiceA, voiceB),
        )
        val encoded = json.encodeToString(state)
        val decoded = json.decodeFromString<PersistedProfileState>(encoded)
        assertEquals(2, decoded.ttsVoices.size)
        assertEquals("v-alex", decoded.aiModels.first().ttsConfig.defaultVoiceEntityId)

        // Legacy profile without ttsVoices / defaultVoiceEntityId
        val legacyJson = """{"aiModels":[{"id":"m1","modelId":"s1","displayName":"Fish","apiKeyId":"k1","role":"TTS","ttsConfig":{"apiFormat":"fish_audio","voiceId":"legacy-ref"}}]}"""
        val legacy = json.decodeFromString<PersistedProfileState>(legacyJson)
        assertTrue(legacy.ttsVoices.isEmpty())
        assertNull(legacy.aiModels.first().ttsConfig.defaultVoiceEntityId)
        assertEquals("legacy-ref", legacy.aiModels.first().ttsConfig.voiceId)

        // Filtering by supportedModelIds
        assertEquals(listOf("v-alex"), voicesForTtsModel(decoded.ttsVoices, "tts-fish").map { it.id })
        assertEquals(listOf("v-alex", "v-maria"), voicesForTtsModel(decoded.ttsVoices, "tts-openai").map { it.id })

        // Pruning removes deleted or non-TTS model references
        val pruned = pruneTtsVoices(decoded.ttsVoices, listOf(openAiTts, llmModel))
        assertEquals(listOf("tts-openai"), pruned.first { it.id == "v-alex" }.supportedModelIds)
        assertEquals(listOf("tts-openai"), pruned.first { it.id == "v-maria" }.supportedModelIds)
    }

    @Test
    fun resolveEffectiveTtsVoiceRespectsPrecedenceAndCacheKeyIsolation() {
        val voiceAlex = TtsVoice(
            id = "v-alex",
            name = "Алексей",
            description = "Баритон",
            voiceId = "ref-alex",
            supportedModelIds = listOf("tts-1"),
        )
        val voiceOlga = TtsVoice(
            id = "v-olga",
            name = "Ольга",
            description = "Тёплый голос",
            voiceId = "ref-olga",
            supportedModelIds = listOf("tts-1"),
        )
        val voiceOtherModel = TtsVoice(
            id = "v-other",
            name = "Чужой",
            voiceId = "ref-other",
            supportedModelIds = listOf("tts-2"),
        )
        val allVoices = listOf(voiceAlex, voiceOlga, voiceOtherModel)

        val modelWithDefault = AiModelConfig(
            id = "tts-1",
            modelId = "s1",
            displayName = "Fish",
            apiKeyId = "k1",
            role = AiModelRole.TTS,
            ttsConfig = TtsModelConfig(voiceId = "manual-ref", defaultVoiceEntityId = "v-alex"),
        )
        // Explicit compatible voice beats model default
        val resExplicit = resolveEffectiveTtsVoice(modelWithDefault, allVoices, explicitVoiceEntityId = "v-olga")
        assertEquals("v-olga", resExplicit.voice?.id)
        assertEquals("ref-olga", resExplicit.effectiveVoiceId)
        assertEquals("Ольга", resExplicit.displayName)

        // Incompatible explicit voice falls back to model default
        val resBadExplicit = resolveEffectiveTtsVoice(modelWithDefault, allVoices, explicitVoiceEntityId = "v-other")
        assertEquals("v-alex", resBadExplicit.voice?.id)
        assertEquals("ref-alex", resBadExplicit.effectiveVoiceId)

        // Model with manual voiceId and no entity default uses manual voiceId
        val modelManualOnly = modelWithDefault.copy(
            ttsConfig = TtsModelConfig(voiceId = "manual-ref", defaultVoiceEntityId = null),
        )
        val resManual = resolveEffectiveTtsVoice(modelManualOnly, allVoices)
        assertNull(resManual.voice)
        assertEquals("manual-ref", resManual.effectiveVoiceId)

        // Model with blank manual voiceId and no explicit default picks first compatible entity
        val modelAutoPick = modelWithDefault.copy(
            ttsConfig = TtsModelConfig(voiceId = "", defaultVoiceEntityId = null),
        )
        val resAuto = resolveEffectiveTtsVoice(modelAutoPick, allVoices)
        assertEquals("v-alex", resAuto.voice?.id)
        assertEquals("ref-alex", resAuto.effectiveVoiceId)

        // Different Voice IDs on the same model produce distinct audio cache profile keys
        val keyAlex = BookAudioChunkStore.computeProfileKey("tts-1", resBadExplicit.effectiveVoiceId, "skill", true)
        val keyOlga = BookAudioChunkStore.computeProfileKey("tts-1", resExplicit.effectiveVoiceId, "skill", true)
        assertNotEquals(keyAlex, keyOlga)
    }

    @Test
    fun fishAudioSendsModelInBodyAndHeaderForZodGateways() {
        val capturedHeaderModel = AtomicReference<String>("")
        val capturedBody = AtomicReference<String>("")
        val fakeMp3 = byteArrayOf(0x49, 0x44, 0x33, 0x04, 0x01, 0x02, 0x03)

        val serverPool = java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = serverPool
        server.createContext("/v1/tts") { ex ->
            capturedHeaderModel.set(ex.requestHeaders.getFirst("model").orEmpty())
            val bodyStr = ex.requestBody.bufferedReader(Charsets.UTF_8).use { it.readText() }
            capturedBody.set(bodyStr)
            val parsed = runCatching { Json.parseToJsonElement(bodyStr) }.getOrNull()
            val bodyModel = (parsed as? kotlinx.serialization.json.JsonObject)
                ?.get("model")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
            if (bodyModel.isNullOrBlank()) {
                val err = """{"success":false,"error":{"name":"ZodError","message":"[{\"expected\":\"string\",\"code\":\"invalid_type\",\"path\":[\"model\"],\"message\":\"Invalid input: expected string, received undefined\"}]"}}"""
                    .toByteArray(Charsets.UTF_8)
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(400, err.size.toLong())
                ex.responseBody.use { it.write(err) }
            } else {
                ex.responseHeaders.add("Content-Type", "audio/mpeg")
                ex.sendResponseHeaders(200, fakeMp3.size.toLong())
                ex.responseBody.use { it.write(fakeMp3) }
            }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val res = TtsSynthesisClient.synthesize(
                text = "[calm] Привет <emphasis>мир</emphasis>!",
                config = TtsEndpointConfig(
                    providerName = "Fish Audio",
                    baseUrl = baseUrl,
                    apiKey = "fish-key",
                    modelId = "s3-pro-free",
                    apiFormat = "fish_audio",
                    voiceId = "mita-voice-id",
                ),
            ).getOrThrow()

            assertArrayEquals(fakeMp3, res.audioBytes)
            assertEquals("s3-pro-free", capturedHeaderModel.get())
            assertTrue(capturedBody.get().contains(""""model":"s3-pro-free""""))
            assertTrue(capturedBody.get().contains("<emphasis>мир</emphasis>"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun resolveApiFormatIgnoresModelNameOnOpenAiGatewaysAndRetriesCompatibly() {
        assertEquals(
            "openai",
            TtsSynthesisClient.resolveApiFormat(
                TtsEndpointConfig(
                    providerName = "Custom Proxy",
                    baseUrl = "https://gateway.example.com/v1",
                    apiKey = "k",
                    modelId = "FishAudio S3 PRO Free",
                    apiFormat = "auto",
                )
            )
        )
        assertEquals(
            "openai",
            TtsSynthesisClient.resolveApiFormat(
                TtsEndpointConfig(
                    providerName = "Fish Audio",
                    baseUrl = "https://gateway.example.com/v1/audio/speech",
                    apiKey = "k",
                    modelId = "s3-pro-free",
                    apiFormat = "auto",
                )
            )
        )
        assertEquals(
            "fish_audio",
            TtsSynthesisClient.resolveApiFormat(
                TtsEndpointConfig(
                    providerName = "Custom",
                    baseUrl = "https://api.fish.audio",
                    apiKey = "k",
                    modelId = "s3-pro-free",
                    apiFormat = "auto",
                )
            )
        )

        // Retry header-only when strict Fish endpoint rejects body "model" with extra_forbidden
        val strictAttempts = java.util.concurrent.atomic.AtomicInteger(0)
        val openAiFallbackAttempts = java.util.concurrent.atomic.AtomicInteger(0)
        val fakeMp3 = byteArrayOf(0x49, 0x44, 0x33, 0x05)
        val serverPool = java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = serverPool
        server.createContext("/strict/v1/tts") { ex ->
            val attempt = strictAttempts.incrementAndGet()
            val bodyStr = ex.requestBody.bufferedReader(Charsets.UTF_8).use { it.readText() }
            if (attempt == 1 && "\"model\"" in bodyStr) {
                val err = """{"error":{"code":"unrecognized_key","message":"Unrecognized key(s) in object: 'model'"}}"""
                    .toByteArray(Charsets.UTF_8)
                ex.sendResponseHeaders(400, err.size.toLong())
                ex.responseBody.use { it.write(err) }
            } else {
                assertFalse(bodyStr.contains("\"model\""))
                ex.sendResponseHeaders(200, fakeMp3.size.toLong())
                ex.responseBody.use { it.write(fakeMp3) }
            }
        }
        server.createContext("/auto-gateway/v1/tts") { ex ->
            openAiFallbackAttempts.incrementAndGet()
            ex.requestBody.use { it.readBytes() }
            val err = """{"error":"not found"}""".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(404, err.size.toLong())
            ex.responseBody.use { it.write(err) }
        }
        server.createContext("/auto-gateway/v1/audio/speech") { ex ->
            openAiFallbackAttempts.incrementAndGet()
            val bodyStr = ex.requestBody.bufferedReader(Charsets.UTF_8).use { it.readText() }
            assertTrue(bodyStr.contains("\"input\""))
            assertTrue(bodyStr.contains(""""model":"s3-pro-free""""))
            ex.sendResponseHeaders(200, fakeMp3.size.toLong())
            ex.responseBody.use { it.write(fakeMp3) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val strictRes = TtsSynthesisClient.synthesize(
                text = "Проверка",
                config = TtsEndpointConfig(
                    providerName = "Fish Audio",
                    baseUrl = "$base/strict",
                    apiKey = "k",
                    modelId = "s3-pro",
                    apiFormat = "fish_audio",
                ),
            ).getOrThrow()
            assertArrayEquals(fakeMp3, strictRes.audioBytes)
            assertEquals(2, strictAttempts.get())

            val fallbackRes = TtsSynthesisClient.synthesize(
                text = "Проверка фоллбэка",
                config = TtsEndpointConfig(
                    providerName = "Fish Audio Proxy",
                    baseUrl = "$base/auto-gateway/v1",
                    apiKey = "k",
                    modelId = "s3-pro-free",
                    apiFormat = "auto",
                ),
            ).getOrThrow()
            assertArrayEquals(fakeMp3, fallbackRes.audioBytes)
            assertEquals(2, openAiFallbackAttempts.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun openRouterAlwaysResolvesToOpenAiSpeechAndNormalizesTtsPath() {
        assertEquals(
            "openai",
            TtsSynthesisClient.resolveApiFormat(
                TtsEndpointConfig(
                    providerName = "OpenRouter",
                    baseUrl = "https://openrouter.ai/api/v1",
                    apiKey = "k",
                    modelId = "fish-audio/s3-pro:free",
                    apiFormat = "fish_audio",
                )
            )
        )
        assertEquals(
            "openai",
            TtsSynthesisClient.resolveApiFormat(
                TtsEndpointConfig(
                    providerName = "Fish Audio via OpenRouter",
                    baseUrl = "https://openrouter.ai/api/v1/tts",
                    apiKey = "k",
                    modelId = "fish-audio/s3-pro:free",
                    apiFormat = "auto",
                )
            )
        )
        assertEquals(
            "https://openrouter.ai/api/v1/audio/speech",
            TtsSynthesisClient.resolveOpenAiSpeechUrl("https://openrouter.ai/api/v1")
        )
        assertEquals(
            "https://openrouter.ai/api/v1/audio/speech",
            TtsSynthesisClient.resolveOpenAiSpeechUrl("https://openrouter.ai/api/v1/tts")
        )
        assertEquals(
            "https://openrouter.ai/api/v1/audio/speech",
            TtsSynthesisClient.resolveOpenAiSpeechUrl("https://openrouter.ai")
        )
    }

    @Test
    fun escapedZodErrorInputTriggersOpenAiFallbackEvenWhenExplicitFishAudio() {
        val exactOpenRouterZodBody = """
            {"success":false,"error":{"name":"ZodError","message":"[\n  {\n    \"code\": \"invalid_union\",\n    \"errors\": [\n      [\n        {\n          \"expected\": \"string\",\n          \"code\": \"invalid_type\",\n          \"path\": [],\n          \"message\": \"Invalid input: expected string, received undefined\"\n        }\n      ],\n      [\n        {\n          \"expected\": \"array\",\n          \"code\": \"invalid_type\",\n          \"path\": [],\n          \"message\": \"Invalid input: expected array, received undefined\"\n        }\n      ]\n    ],\n    \"path\": [\n      \"input\"\n    ]\n  }\n]"}}
        """.trimIndent()
        assertTrue(TtsSynthesisClient.errorMentionsField(exactOpenRouterZodBody, "input"))
        val formattedErr = TtsSynthesisClient.formatHttpError(400, exactOpenRouterZodBody)
        assertTrue(formattedErr.contains("ZodError"))
        assertTrue(formattedErr.contains("`input`"))
        assertTrue(formattedErr.contains("expected string"))

        val fakeMp3 = byteArrayOf(0x49, 0x44, 0x33, 0x06, 0x01, 0x02)
        val capturedSpeechBody = AtomicReference<String>("")
        val capturedTtsOnlyBody = AtomicReference<String>("")
        val capturedNoVoiceBody = AtomicReference<String>("")
        val serverPool = java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = serverPool

        // Gateway A: /v1/tts rejects `text` with OpenRouter escaped ZodError; /v1/audio/speech succeeds
        server.createContext("/proxy-a/v1/tts") { ex ->
            ex.requestBody.use { it.readBytes() }
            val err = exactOpenRouterZodBody.toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(400, err.size.toLong())
            ex.responseBody.use { it.write(err) }
        }
        server.createContext("/proxy-a/v1/audio/speech") { ex ->
            val bodyStr = ex.requestBody.bufferedReader(Charsets.UTF_8).use { it.readText() }
            capturedSpeechBody.set(bodyStr)
            ex.responseHeaders.add("Content-Type", "audio/mpeg")
            ex.sendResponseHeaders(200, fakeMp3.size.toLong())
            ex.responseBody.use { it.write(fakeMp3) }
        }

        // Gateway B: only mounts /v1/tts (no /v1/audio/speech -> 404) and expects OpenRouter `input`
        server.createContext("/proxy-b/v1/tts") { ex ->
            val bodyStr = ex.requestBody.bufferedReader(Charsets.UTF_8).use { it.readText() }
            if ("\"input\"" in bodyStr) {
                capturedTtsOnlyBody.set(bodyStr)
                ex.responseHeaders.add("Content-Type", "audio/mpeg")
                ex.sendResponseHeaders(200, fakeMp3.size.toLong())
                ex.responseBody.use { it.write(fakeMp3) }
            } else {
                val err = exactOpenRouterZodBody.toByteArray(Charsets.UTF_8)
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(400, err.size.toLong())
                ex.responseBody.use { it.write(err) }
            }
        }
        server.createContext("/proxy-b/v1/audio/speech") { ex ->
            ex.requestBody.use { it.readBytes() }
            val err = """{"error":"not found"}""".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(404, err.size.toLong())
            ex.responseBody.use { it.write(err) }
        }

        // Gateway C: OpenRouter-style non-OpenAI model with blank voice must NOT send "alloy"
        server.createContext("/proxy-c/v1/audio/speech") { ex ->
            val bodyStr = ex.requestBody.bufferedReader(Charsets.UTF_8).use { it.readText() }
            capturedNoVoiceBody.set(bodyStr)
            ex.responseHeaders.add("Content-Type", "audio/mpeg")
            ex.sendResponseHeaders(200, fakeMp3.size.toLong())
            ex.responseBody.use { it.write(fakeMp3) }
        }

        // Gateway D: HTTP 200 with JSON error payload must fail cleanly instead of caching JSON as mp3
        server.createContext("/proxy-d/v1/audio/speech") { ex ->
            ex.requestBody.use { it.readBytes() }
            val err = """{"error":{"message":"Upstream quota exceeded"}}""".toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            ex.sendResponseHeaders(200, err.size.toLong())
            ex.responseBody.use { it.write(err) }
        }

        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"

            // Even with explicit apiFormat="fish_audio", non-fish.audio gateway demanding `input` falls back to OpenAI/OpenRouter
            val resA = TtsSynthesisClient.synthesize(
                text = "[calm] Предисловие.",
                config = TtsEndpointConfig(
                    providerName = "Custom OpenRouter Proxy",
                    baseUrl = "$base/proxy-a/v1",
                    apiKey = "k",
                    modelId = "fish-audio/s3-pro:free",
                    apiFormat = "fish_audio",
                    voiceId = "mita-voice-hash",
                ),
            ).getOrThrow()
            assertArrayEquals(fakeMp3, resA.audioBytes)
            assertTrue(capturedSpeechBody.get().contains(""""input":"[calm] Предисловие.""""))
            assertTrue(capturedSpeechBody.get().contains(""""model":"fish-audio/s3-pro:free""""))
            assertTrue(capturedSpeechBody.get().contains(""""voice":"mita-voice-hash""""))
            assertTrue(resA.telemetryLog.promptTextBlocks.first().contains("/proxy-a/v1/audio/speech"))
            assertTrue(resA.telemetryLog.promptTextBlocks.first().contains("voice=mita-voice-hash"))

            // Gateway B: falls back to original /v1/tts with `input` body when /v1/audio/speech returns 404
            val resB = TtsSynthesisClient.synthesize(
                text = "Тест только на /v1/tts",
                config = TtsEndpointConfig(
                    providerName = "Custom Proxy B",
                    baseUrl = "$base/proxy-b/v1",
                    apiKey = "k",
                    modelId = "fish-audio/s3-pro:free",
                    apiFormat = "fish_audio",
                ),
            ).getOrThrow()
            assertArrayEquals(fakeMp3, resB.audioBytes)
            assertTrue(capturedTtsOnlyBody.get().contains(""""input":"Тест только на /v1/tts""""))
            assertFalse(capturedTtsOnlyBody.get().contains(""""voice":"alloy""""))

            // Gateway C: blank voice for non-OpenAI model omits "voice" instead of forcing "alloy"
            val resC = TtsSynthesisClient.synthesize(
                text = "Без указанного голоса",
                config = TtsEndpointConfig(
                    providerName = "Custom Proxy C",
                    baseUrl = "$base/proxy-c/v1",
                    apiKey = "k",
                    modelId = "fish-audio/s3-pro:free",
                    apiFormat = "openai",
                    voiceId = "",
                ),
            ).getOrThrow()
            assertArrayEquals(fakeMp3, resC.audioBytes)
            assertFalse(capturedNoVoiceBody.get().contains("\"voice\""))

            // Gateway D: HTTP 200 JSON response must be rejected
            val resD = TtsSynthesisClient.synthesize(
                text = "Проверка JSON 200",
                config = TtsEndpointConfig(
                    providerName = "Custom Proxy D",
                    baseUrl = "$base/proxy-d/v1",
                    apiKey = "k",
                    modelId = "fish-audio/s3-pro:free",
                    apiFormat = "openai",
                ),
            )
            assertTrue(resD.isFailure)
            assertTrue(resD.exceptionOrNull()?.message.orEmpty().contains("non-audio"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun llmPlaceholderVoiceIdDoesNotOverrideConfiguredVoice() {
        val capturedTtsBody = AtomicReference<String>("")
        val fakeMp3 = byteArrayOf(0x49, 0x44, 0x33, 0x07, 0x01, 0x02)
        val serverPool = java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = serverPool
        server.createContext("/v1/chat/completions") { ex ->
            ex.requestBody.use { it.readBytes() }
            val responseJson = """
                {
                  "id": "chatcmpl-voice",
                  "choices": [{
                    "index": 0,
                    "message": {
                      "role": "assistant",
                      "content": null,
                      "tool_calls": [{
                        "id": "call_voice",
                        "type": "function",
                        "function": {
                          "name": "synthesize_tts_chunk",
                          "arguments": "{\"marked_text\":\"[calm] Проверка голоса.\",\"voice_id\":\"default\",\"emotion_summary\":\"Спокойно\"}"
                        }
                      }]
                    }
                  }]
                }
            """.trimIndent().toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, responseJson.size.toLong())
            ex.responseBody.use { it.write(responseJson) }
        }
        server.createContext("/v1/audio/speech") { ex ->
            capturedTtsBody.set(ex.requestBody.bufferedReader(Charsets.UTF_8).use { it.readText() })
            ex.responseHeaders.add("Content-Type", "audio/mpeg")
            ex.sendResponseHeaders(200, fakeMp3.size.toLong())
            ex.responseBody.use { it.write(fakeMp3) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val res = BookTtsMarkupClient.prepareAndSynthesizeWithSkill(
                rawText = "Проверка голоса.",
                previousContext = "",
                skillMarkdown = "# Skill\nИспользуй [calm].",
                llmConfig = LlmEndpointConfig("MockLLM", "$base/v1", "k", "mock-llm"),
                ttsConfig = TtsEndpointConfig(
                    providerName = "OpenRouter Proxy",
                    baseUrl = "$base/v1",
                    apiKey = "k",
                    modelId = "fish-audio/s3-pro:free",
                    apiFormat = "openai",
                    voiceId = "mita-configured-id",
                ),
            ).getOrThrow()
            assertNull(res.voiceOverride)
            assertTrue(capturedTtsBody.get().contains(""""voice":"mita-configured-id""""))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun markupCacheReusesMarkupWhenOnlyVoiceChanges() = runBlocking {
        val llmCalls = AtomicInteger(0)
        val ttsCalls = AtomicInteger(0)
        val capturedVoices = mutableListOf<String>()
        val capturedInputs = mutableListOf<String>()
        val fakeMp3 = ByteArray(2048) { idx -> if (idx < 3) byteArrayOf(0x49, 0x44, 0x33)[idx] else (idx and 0x7F).toByte() }

        val serverPool = java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = serverPool
        server.createContext("/v1/chat/completions") { ex ->
            llmCalls.incrementAndGet()
            ex.requestBody.use { it.readBytes() }
            val responseJson = """
                {
                  "id": "chatcmpl-cache",
                  "choices": [{
                    "index": 0,
                    "message": {
                      "role": "assistant",
                      "content": null,
                      "tool_calls": [{
                        "id": "call_cache",
                        "type": "function",
                        "function": {
                          "name": "synthesize_tts_chunk",
                          "arguments": "{\"marked_text\":\"[calm] Общая разметка фрагмента.\",\"emotion_summary\":\"Спокойный тон\"}"
                        }
                      }]
                    }
                  }]
                }
            """.trimIndent().toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, responseJson.size.toLong())
            ex.responseBody.use { it.write(responseJson) }
        }
        server.createContext("/v1/audio/speech") { ex ->
            ttsCalls.incrementAndGet()
            val bodyStr = ex.requestBody.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val obj = Json.parseToJsonElement(bodyStr) as kotlinx.serialization.json.JsonObject
            synchronized(capturedVoices) {
                capturedVoices += (obj["voice"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
                capturedInputs += (obj["input"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
            }
            ex.responseHeaders.add("Content-Type", "audio/mpeg")
            ex.sendResponseHeaders(200, fakeMp3.size.toLong())
            ex.responseBody.use { it.write(fakeMp3) }
        }
        server.start()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val store = BookAudioChunkStore(temp.newFolder("voice_markup_reuse"))
            val orchestrator = BookTtsPipelineOrchestrator(
                bookId = "book-voice-switch",
                bookTitle = "Книга",
                chunkStore = store,
                ioScope = scope,
                onTelemetryLogs = {},
            )
            val plan = TtsChunkPlan(
                sectionIndex = 0,
                chunkIndex = 0,
                startParagraphIndex = 0,
                endParagraphIndex = 0,
                text = "Общая разметка фрагмента.",
                previousContext = "",
                textHash = BookTtsChunker.sha256Short("Общая разметка фрагмента."),
            )
            val model1 = AiModelConfig("tts-model-1", "fish-audio/s3-pro:free", "Fish S3", "k1", AiModelRole.TTS)
            val llmEndpoint = LlmEndpointConfig("MockLLM", "$base/v1", "k", "mock-llm")

            // 1. Voice A -> invokes LLM once + TTS once
            val pipeVoiceA = ResolvedBookTtsPipeline(
                ttsModel = model1,
                ttsEndpoint = TtsEndpointConfig("OpenRouter Proxy", "$base/v1", "k", "fish-audio/s3-pro:free", "openai", voiceId = "voice-mita"),
                llmEndpoint = llmEndpoint,
                skillName = "fish.md",
                skillContent = "# Skill v1",
                chunkMinChars = 200,
                chunkMaxChars = 600,
            )
            val resA = orchestrator.synthesizeToCache(plan, pipeVoiceA, useMarkup = true).getOrThrow()
            assertEquals("[calm] Общая разметка фрагмента.", resA.second.markedText)
            assertEquals(1, llmCalls.get())
            assertEquals(1, ttsCalls.get())

            // 2. Same TTS model + same skill, ONLY voice changed to Voice B -> reuses cached markup (0 new LLM calls!)
            val pipeVoiceB = pipeVoiceA.copy(
                ttsEndpoint = pipeVoiceA.ttsEndpoint.copy(voiceId = "voice-alex"),
            )
            val resB = orchestrator.synthesizeToCache(plan, pipeVoiceB, useMarkup = true).getOrThrow()
            assertEquals("[calm] Общая разметка фрагмента.", resB.second.markedText)
            assertEquals(1, llmCalls.get())
            assertEquals(2, ttsCalls.get())
            assertEquals(listOf("voice-mita", "voice-alex"), capturedVoices)
            assertEquals(listOf("[calm] Общая разметка фрагмента.", "[calm] Общая разметка фрагмента."), capturedInputs)

            // 3. Different TTS model -> generates fresh markup (LLM count becomes 2)
            val model2 = AiModelConfig("tts-model-2", "openai/tts-1", "OpenAI TTS", "k1", AiModelRole.TTS)
            val pipeModel2 = pipeVoiceB.copy(ttsModel = model2)
            orchestrator.synthesizeToCache(plan, pipeModel2, useMarkup = true).getOrThrow()
            assertEquals(2, llmCalls.get())
            assertEquals(3, ttsCalls.get())
        } finally {
            scope.cancel()
            server.stop(0)
        }
    }

    @Test
    fun parallelBatchMarkupRunsConcurrentlyAndStreamsAudioBeforeEof() = runBlocking {
        val activeLlm = AtomicInteger(0)
        val maxConcurrentLlm = AtomicInteger(0)
        val allowSecondAudioHalf = CountDownLatch(1)
        val firstChunk = ByteArray(12 * 1024) { 0x55 }
        val secondChunk = ByteArray(4 * 1024) { 0x66 }

        val serverPool = java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = serverPool
        server.createContext("/v1/chat/completions") { ex ->
            val cur = activeLlm.incrementAndGet()
            maxConcurrentLlm.accumulateAndGet(cur, ::maxOf)
            try {
                ex.requestBody.use { it.readBytes() }
                Thread.sleep(150L)
                val responseJson = """
                    {
                      "id": "chatcmpl-batch",
                      "choices": [{
                        "index": 0,
                        "message": {
                          "role": "assistant",
                          "content": null,
                          "tool_calls": [{
                            "id": "call_batch",
                            "type": "function",
                            "function": {
                              "name": "synthesize_tts_chunk",
                              "arguments": "{\"marked_text\":\"[calm] Потоковый фрагмент.\",\"emotion_summary\":\"Спокойно\"}"
                            }
                          }]
                        }
                      }]
                    }
                """.trimIndent().toByteArray(Charsets.UTF_8)
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, responseJson.size.toLong())
                ex.responseBody.use { it.write(responseJson) }
            } finally {
                activeLlm.decrementAndGet()
            }
        }
        server.createContext("/v1/audio/speech") { ex ->
            ex.requestBody.use { it.readBytes() }
            ex.responseHeaders.add("Content-Type", "audio/mpeg")
            // Chunked streaming response (length = 0 in com.sun.net.httpserver means chunked transfer encoding!)
            ex.sendResponseHeaders(200, 0L)
            ex.responseBody.use { out ->
                out.write(firstChunk)
                out.flush()
                allowSecondAudioHalf.await(5, TimeUnit.SECONDS)
                out.write(secondChunk)
                out.flush()
            }
        }
        server.start()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val store = BookAudioChunkStore(temp.newFolder("parallel_stream"))
            val orchestrator = BookTtsPipelineOrchestrator(
                bookId = "book-stream",
                bookTitle = "Стрим",
                chunkStore = store,
                ioScope = scope,
                onTelemetryLogs = {},
                markupConcurrency = 3,
                synthesisConcurrency = 2,
            )
            val plans = (0..3).map { idx ->
                val txt = "Участок книги номер $idx для параллельной разметки и стриминга."
                TtsChunkPlan(0, idx, idx, idx, txt, "", BookTtsChunker.sha256Short(txt))
            }
            val pipeline = ResolvedBookTtsPipeline(
                ttsModel = AiModelConfig("tts-s3", "fish-audio/s3-pro:free", "Fish S3", "k1", AiModelRole.TTS),
                ttsEndpoint = TtsEndpointConfig("OpenRouter Proxy", "$base/v1", "k", "fish-audio/s3-pro:free", "openai", voiceId = "mita"),
                llmEndpoint = LlmEndpointConfig("MockLLM", "$base/v1", "k", "mock-llm"),
                skillName = "fish.md",
                skillContent = "# Skill",
                chunkMinChars = 200,
                chunkMaxChars = 600,
            )

            // 1. Launch parallel batch markup for all 4 chunks
            orchestrator.launchParallelMarkupBatch(plans, pipeline, useMarkup = true)
            for (plan in plans) {
                assertTrue(orchestrator.obtainOrPrepareMarkup(plan, pipeline, useMarkup = true).isSuccess)
            }
            assertTrue("Expected concurrent LLM markup >= 2, was ${maxConcurrentLlm.get()}", maxConcurrentLlm.get() >= 2)

            // 2. Acquire playable stream for chunk 0 -> MUST return live stream BEFORE second HTTP half is released!
            val handle = orchestrator.acquirePlayableStream(plans[0], pipeline, useMarkup = true).getOrThrow()
            val liveSource = handle.source as? AudioChunkSource.LiveStream
            assertNotNull("Expected live StreamingAudioBuffer source", liveSource)
            assertFalse("Stream must still be active before server sends second half", liveSource!!.buffer.isCompleted)

            // Consumer can read first streamed bytes immediately while server is paused mid-stream
            val headBuf = ByteArray(1024)
            val readFirst = liveSource.buffer.readAt(0L, headBuf, 0, headBuf.size)
            assertEquals(1024, readFirst)
            assertEquals(0x55.toByte(), headBuf[0])

            // Release second half of HTTP response -> stream completes & atomically caches full file
            allowSecondAudioHalf.countDown()
            val (savedFile, _) = handle.completion.await().getOrThrow()
            assertTrue(liveSource.buffer.isCompleted)
            assertEquals(firstChunk.size + secondChunk.size, savedFile.length().toInt())
        } finally {
            allowSecondAudioHalf.countDown()
            scope.cancel()
            server.stop(0)
            serverPool.shutdownNow()
        }
    }

    @Test
    fun mpegFrameParserWavParserAndPcmBoundaryProcessorWorkCleanly() {
        // Build ID3v2 header (10 + 5 bytes) + 3 valid MPEG-1 Layer III 128kbps 44100Hz mono frames (417 bytes each)
        val id3 = byteArrayOf(
            'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(),
            3, 0, 0, 0, 0, 0, 5,
            1, 2, 3, 4, 5,
        )
        // Header: 0xFF 0xFB (MPEG1, Layer III, no CRC), 0x90 (128kbps, 44100Hz, no padding), 0xC0 (mono)
        val frameSize = (144_000 * 128) / 44100 // 417 bytes
        fun makeMp3Frame(fill: Byte): ByteArray = ByteArray(frameSize) { i ->
            when (i) {
                0 -> 0xFF.toByte()
                1 -> 0xFB.toByte()
                2 -> 0x90.toByte()
                3 -> 0xC0.toByte()
                else -> fill
            }
        }
        val streamBuf = StreamingAudioBuffer()
        streamBuf.append(id3)
        streamBuf.append(makeMp3Frame(0x11))
        streamBuf.append(makeMp3Frame(0x22))
        streamBuf.append(makeMp3Frame(0x33))
        streamBuf.complete()

        assertTrue(MpegAudioFrameParser.isLikelyMp3Prefix(streamBuf.snapshotBytes()))
        val frames = mutableListOf<MpegAudioFrame>()
        streamBuf.openInputStream().use { input ->
            val reader = MpegFrameStreamReader(input)
            while (true) {
                val f = reader.nextFrame() ?: break
                frames += f
            }
        }
        assertEquals(3, frames.size)
        assertEquals(44100, frames[0].sampleRate)
        assertEquals(1, frames[0].channelCount)
        assertEquals(frameSize, frames[0].data.size)
        assertEquals(0x11.toByte(), frames[0].data[4])
        assertEquals(0x33.toByte(), frames[2].data[4])

        // WAV parser test (16-bit PCM mono 24kHz with a LIST chunk before data)
        val wavBytes = java.io.ByteArrayOutputStream().apply {
            write("RIFF".toByteArray())
            write(byteArrayOf(64, 0, 0, 0))
            write("WAVE".toByteArray())
            write("fmt ".toByteArray())
            write(byteArrayOf(16, 0, 0, 0)) // fmt size
            write(byteArrayOf(1, 0)) // PCM
            write(byteArrayOf(1, 0)) // mono
            write(byteArrayOf(0xC0.toByte(), 0x5D, 0, 0)) // 24000 Hz
            write(byteArrayOf(0x80.toByte(), 0xBB.toByte(), 0, 0)) // byte rate
            write(byteArrayOf(2, 0)) // block align
            write(byteArrayOf(16, 0)) // bits per sample
            write("LIST".toByteArray())
            write(byteArrayOf(4, 0, 0, 0))
            write("INFO".toByteArray())
            write("data".toByteArray())
            write(byteArrayOf(4, 0, 0, 0))
            write(byteArrayOf(0x01, 0x02, 0x03, 0x04))
        }.toByteArray()
        assertTrue(WavHeaderParser.isWavPrefix(wavBytes))
        wavBytes.inputStream().use { input ->
            val info = WavHeaderParser.parseUntilData(input)
            assertNotNull(info)
            assertEquals(24000, info!!.sampleRate)
            assertEquals(1, info.channelCount)
            assertEquals(4L, info.dataSizeBytes)
            assertEquals(0x01, input.read())
        }

        // PCM boundary trimming, fades, and format conversion
        val sr = 1000 // 1 sample per ms for simple verification
        val padded = ShortArray(300) { i -> if (i in 100..199) 5000.toShort() else 0.toShort() }
        val leadTrimmed = PcmBoundaryProcessor.trimLeadingSilence(padded, channels = 1, sampleRate = sr, maxKeepMs = 10)
        assertEquals(210, leadTrimmed.size) // kept 10ms leading + 100ms speech + 100ms trailing
        val bothTrimmed = PcmBoundaryProcessor.trimTrailingSilence(leadTrimmed, channels = 1, sampleRate = sr, maxKeepMs = 20)
        assertEquals(130, bothTrimmed.size) // 10ms leading + 100ms speech + 20ms trailing

        val fadeSamples = ShortArray(20) { 10_000.toShort() }
        PcmBoundaryProcessor.applyFadeIn(fadeSamples, channels = 1, sampleRate = 1000, fadeMs = 4)
        PcmBoundaryProcessor.applyFadeOut(fadeSamples, channels = 1, sampleRate = 1000, fadeMs = 4)
        assertEquals(0.toShort(), fadeSamples.first())
        assertEquals(0.toShort(), fadeSamples.last())
        assertEquals(10_000.toShort(), fadeSamples[10])

        val stereoUpsampled = PcmBoundaryProcessor.convertFormat(
            pcm = ShortArray(24) { 1000.toShort() },
            srcRate = 24_000,
            srcChannels = 1,
            dstRate = 48_000,
            dstChannels = 2,
        )
        assertEquals(48 * 2, stereoUpsampled.size)
        assertEquals(1000.toShort(), stereoUpsampled[0])
        assertEquals(1000.toShort(), stereoUpsampled[1])
    }

    @Test
    fun mpegFrameReaderSkipsVbrMetadataFramesAndEstimatesDuration() {
        val frameSize = (144_000 * 128) / 44100 // 417 bytes, ~26.12 ms per frame
        fun makeMp3Frame(fill: Byte, vbrTag: String? = null): ByteArray {
            val data = ByteArray(frameSize) { i ->
                when (i) {
                    0 -> 0xFF.toByte()
                    1 -> 0xFB.toByte()
                    2 -> 0x90.toByte()
                    3 -> 0xC0.toByte()
                    else -> fill
                }
            }
            if (vbrTag != null) {
                val tagBytes = vbrTag.toByteArray(Charsets.US_ASCII)
                System.arraycopy(tagBytes, 0, data, 21, tagBytes.size)
            }
            return data
        }

        val streamBuf = StreamingAudioBuffer()
        streamBuf.append(makeMp3Frame(0x00, vbrTag = "Xing"))
        streamBuf.append(makeMp3Frame(0x00, vbrTag = "Info"))
        streamBuf.append(makeMp3Frame(0x21))
        streamBuf.append(makeMp3Frame(0x22))
        streamBuf.append(makeMp3Frame(0x23))
        streamBuf.append(makeMp3Frame(0x24))
        streamBuf.complete()

        val frames = mutableListOf<MpegAudioFrame>()
        streamBuf.openInputStream().use { input ->
            val reader = MpegFrameStreamReader(input)
            while (true) {
                val f = reader.nextFrame() ?: break
                frames += f
            }
        }
        assertEquals("Xing and Info metadata frames must be skipped", 4, frames.size)
        assertEquals(0x21.toByte(), frames[0].data[4])
        assertEquals(0x24.toByte(), frames[3].data[4])

        // 4 real frames of 1152 samples @ 44100 Hz ≈ 104 ms
        val estimatedMp3Ms = MpegAudioFrameParser.estimateDurationMs(streamBuf.snapshotBytes())
        assertTrue("Expected ~104 ms, got $estimatedMp3Ms", estimatedMp3Ms in 95L..115L)

        // WAV duration estimation: 24000 Hz, 16-bit mono = 48000 bytes/sec -> 48000 data bytes = 1000 ms
        val wavDataBytes = 48_000
        val wavBytes = java.io.ByteArrayOutputStream().apply {
            write("RIFF".toByteArray())
            write(byteArrayOf(0, 0, 0, 0))
            write("WAVE".toByteArray())
            write("fmt ".toByteArray())
            write(byteArrayOf(16, 0, 0, 0))
            write(byteArrayOf(1, 0)) // PCM
            write(byteArrayOf(1, 0)) // mono
            write(byteArrayOf(0xC0.toByte(), 0x5D, 0, 0)) // 24000 Hz
            write(byteArrayOf(0x80.toByte(), 0xBB.toByte(), 0, 0))
            write(byteArrayOf(2, 0))
            write(byteArrayOf(16, 0))
            write("data".toByteArray())
            write(
                byteArrayOf(
                    (wavDataBytes and 0xFF).toByte(),
                    ((wavDataBytes ushr 8) and 0xFF).toByte(),
                    ((wavDataBytes ushr 16) and 0xFF).toByte(),
                    ((wavDataBytes ushr 24) and 0xFF).toByte(),
                )
            )
            write(ByteArray(wavDataBytes))
        }.toByteArray()
        assertEquals(1_000L, MpegAudioFrameParser.estimateDurationMs(wavBytes))
    }

    @Test
    fun durationEstimatorPlansMinuteReserveAndScalesWithSpeed() {
        // 20 synthetic chunks across two chapters, each ~400 chars (~30 sec at 1.0x)
        val candidates = (0 until 20).map { i ->
            val txt = "А".repeat(400)
            TtsChunkPlan(
                sectionIndex = i / 10,
                chunkIndex = i % 10,
                startParagraphIndex = i % 10,
                endParagraphIndex = i % 10,
                text = txt,
                previousContext = "",
                textHash = "h$i",
            )
        }

        // 1 minute at 1.0x -> 2 chunks (2 * 30s = 60s)
        val oneMin = BookTtsDurationEstimator.planLookaheadChunksForMinutes(candidates, targetMinutes = 1, playbackSpeed = 1.0f)
        assertEquals(2, oneMin.size)

        // 3 minutes at 1.0x -> 6 chunks (6 * 30s = 180s)
        val threeMin = BookTtsDurationEstimator.planLookaheadChunksForMinutes(candidates, targetMinutes = 3, playbackSpeed = 1.0f)
        assertEquals(6, threeMin.size)

        // 3 minutes at 1.5x -> each 30s audio chunk lasts only 20s of listening -> needs 9 chunks
        val threeMinFast = BookTtsDurationEstimator.planLookaheadChunksForMinutes(candidates, targetMinutes = 3, playbackSpeed = 1.5f)
        assertEquals(9, threeMinFast.size)

        // 6 minutes at 1.0x crosses from section 0 into section 1 seamlessly (12 chunks)
        val sixMin = BookTtsDurationEstimator.planLookaheadChunksForMinutes(candidates, targetMinutes = 6, playbackSpeed = 1.0f)
        assertEquals(12, sixMin.size)
        assertEquals(0, sixMin.first().sectionIndex)
        assertEquals(1, sixMin.last().sectionIndex)
    }

    @Test
    fun bookStateStorePersistsExactAudioMomentAndTtsBufferReserveSetting() {
        val dir = temp.newFolder("audio_resume_state")
        val store = BookStateStore(dir)
        val bookId = "book-resume-42"

        val saved = store.load(bookId, "Аудиокнига").copy(
            lastAudioSectionIndex = 4,
            lastAudioChunkIndex = 7,
            lastAudioPositionMs = 23_450L,
            lastAudioSpeed = 1.5f,
            hasSavedAudioPosition = true,
            lastTtsModelId = "tts-fish",
            lastVoiceEntityId = "v-mita",
        )
        store.save(saved)

        val reloaded = store.load(bookId)
        assertEquals(4, reloaded.lastAudioSectionIndex)
        assertEquals(7, reloaded.lastAudioChunkIndex)
        assertEquals(23_450L, reloaded.lastAudioPositionMs)
        assertEquals(1.5f, reloaded.lastAudioSpeed, 0.001f)
        assertTrue(reloaded.hasSavedAudioPosition)
        assertEquals("tts-fish", reloaded.lastTtsModelId)
        assertEquals("v-mita", reloaded.lastVoiceEntityId)

        // Legacy book state JSON without new millisecond/speed/flag fields deserializes cleanly
        val legacyFile = java.io.File(dir, "legacy-book.json")
        legacyFile.writeText("""{"bookId":"legacy-book","bookTitle":"Старая","lastAudioSectionIndex":2,"lastAudioChunkIndex":3}""")
        val legacyLoaded = store.load("legacy-book")
        assertEquals(2, legacyLoaded.lastAudioSectionIndex)
        assertEquals(3, legacyLoaded.lastAudioChunkIndex)
        assertEquals(0L, legacyLoaded.lastAudioPositionMs)
        assertEquals(1.0f, legacyLoaded.lastAudioSpeed, 0.001f)
        assertFalse(legacyLoaded.hasSavedAudioPosition)

        // TtsModelConfig.bufferAheadMinutes defaults to 3 on legacy profiles and round-trips custom values
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val legacyProfile = json.decodeFromString<PersistedProfileState>(
            """{"aiModels":[{"id":"m1","modelId":"s1","displayName":"Fish","apiKeyId":"k1","role":"TTS","ttsConfig":{"apiFormat":"fish_audio"}}]}"""
        )
        assertEquals(3, legacyProfile.aiModels.first().ttsConfig.bufferAheadMinutes)

        val customConfig = TtsModelConfig(bufferAheadMinutes = 10)
        val roundTripped = json.decodeFromString<TtsModelConfig>(json.encodeToString(customConfig))
        assertEquals(10, roundTripped.bufferAheadMinutes)
    }

    @Test
    fun audioChunkStoreCachesManifestsInMemoryAndInvalidatesOnClear() {
        val dir = temp.newFolder("manifest_cache")
        val store = BookAudioChunkStore(dir)
        val plan = TtsChunkPlan(
            sectionIndex = 0,
            chunkIndex = 0,
            startParagraphIndex = 0,
            endParagraphIndex = 0,
            text = "Тестовый фрагмент.",
            previousContext = "",
            textHash = BookTtsChunker.sha256Short("Тестовый фрагмент."),
        )
        val prof = BookAudioChunkStore.computeProfileKey("m1", "v1", "", useSkillMarkup = false)
        val markupKey = BookAudioChunkStore.computeMarkupKey("m1", "# Skill", useSkillMarkup = true)

        store.saveChunk(
            bookId = "book-cache",
            profileKey = prof,
            bookTitle = "Тест",
            ttsModelName = "M1",
            skillName = "",
            plan = plan,
            audioBytes = byteArrayOf(1, 2, 3),
            fileExtension = "mp3",
            mimeType = "audio/mpeg",
            markedText = "",
            emotionSummary = "",
            usedToolCall = false,
        )
        store.saveMarkup(
            bookId = "book-cache",
            markupKey = markupKey,
            ttsModelId = "m1",
            skillName = "skill.md",
            plan = plan,
            markedText = "(calm) Тестовый фрагмент.",
            emotionSummary = "Спокойно",
        )

        // Delete manifest JSONs externally: in-memory cache still serves the loaded entries
        java.io.File(dir, "book-cache").walkTopDown().filter { it.name == "manifest.json" }.forEach { it.delete() }
        assertEquals(1, store.loadManifest("book-cache", prof).entries.size)
        assertEquals(1, store.loadMarkupManifest("book-cache", markupKey).entries.size)

        // clearBookCache drops both disk files and cached manifests
        store.clearBookCache("book-cache")
        assertTrue(store.loadManifest("book-cache", prof).entries.isEmpty())
        assertTrue(store.loadMarkupManifest("book-cache", markupKey).entries.isEmpty())
    }
}
