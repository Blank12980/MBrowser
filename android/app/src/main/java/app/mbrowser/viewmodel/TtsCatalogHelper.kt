package app.mbrowser.viewmodel

import android.net.Uri
import app.mbrowser.R
import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.ResolvedAiModelRuntime
import app.mbrowser.data.TtsModelConfig
import app.mbrowser.data.TtsVoice
import app.mbrowser.data.voicesForTtsModel
import app.mbrowser.engine.appStr
import app.mbrowser.engine.book.LOCAL_PIPER_TTS_MODEL_ID
import app.mbrowser.engine.book.LocalTtsSynthesizer
import app.mbrowser.engine.book.ResolvedBookTtsPipeline
import app.mbrowser.engine.book.TtsEndpointConfig
import app.mbrowser.engine.book.buildLocalPiperModelConfig
import app.mbrowser.engine.book.buildLocalPiperTtsVoices

class TtsCatalogHelper internal constructor(
    private val state: UiStateHolder,
    private val persistence: ProfilePersistencePort,
    private val gateway: AiModelsGateway,
    private val localSynthesizer: LocalTtsSynthesizer? = null,
) {
    private companion object {
        const val MAX_TTS_BUFFER_MINUTES = 15
    }

    fun addOrUpdateTtsVoice(
        name: String,
        description: String,
        voiceId: String,
        supportedModelIds: List<String>,
        existingId: String? = null,
    ): TtsVoice {
        val validTtsModelIds = state.value.aiModels.filter { it.role == AiModelRole.TTS }.map { it.id }.toSet()
        val cleanSupported = supportedModelIds.map { it.trim() }.filter { it in validTtsModelIds }.distinct()
        val cleanVoiceId = voiceId.trim()
        val saved = TtsVoice(
            id = existingId ?: "voice-${System.currentTimeMillis()}-${cleanVoiceId.hashCode().toUInt()}",
            name = name.trim().ifBlank { cleanVoiceId },
            description = description.trim(),
            voiceId = cleanVoiceId,
            supportedModelIds = cleanSupported,
        )
        state.update { st ->
            val nextVoices = if (existingId != null && st.ttsVoices.any { it.id == existingId }) {
                st.ttsVoices.map { if (it.id == existingId) saved else it }
            } else {
                st.ttsVoices + saved
            }
            val nextModels = st.aiModels.map { m ->
                if (m.role == AiModelRole.TTS &&
                    m.ttsConfig.defaultVoiceEntityId == saved.id &&
                    m.id !in saved.supportedModelIds
                ) {
                    m.copy(ttsConfig = m.ttsConfig.copy(defaultVoiceEntityId = null))
                } else m
            }
            st.copy(
                ttsVoices = nextVoices,
                aiModels = nextModels,
                statusBanner = appStr(R.string.tts_voice_saved_named, "Voice \"%1\$s\" saved", saved.name),
            )
        }
        persistence.persistActiveProfile()
        return saved
    }

    fun deleteTtsVoice(voiceEntityId: String) {
        state.update { st ->
            val nextVoices = st.ttsVoices.filterNot { it.id == voiceEntityId }
            val nextModels = st.aiModels.map { m ->
                if (m.role == AiModelRole.TTS && m.ttsConfig.defaultVoiceEntityId == voiceEntityId) {
                    m.copy(ttsConfig = m.ttsConfig.copy(defaultVoiceEntityId = null))
                } else m
            }
            st.copy(
                ttsVoices = nextVoices,
                aiModels = nextModels,
                statusBanner = appStr(R.string.tts_voice_deleted, "Voice deleted"),
            )
        }
        persistence.persistActiveProfile()
    }

    fun importTtsSkillFile(uri: Uri): Triple<String, String, String>? {
        val (name, path) = gateway.importTtsSkillFromUri(uri) ?: return null
        return Triple(name, path, gateway.readTtsSkillContent(path))
    }

    fun saveTtsSkillMarkdown(name: String, content: String): Pair<String, String> {
        val cleanName = name.trim().ifBlank { "tts_skill.md" }
        val finalName = if (cleanName.endsWith(".md", true) || cleanName.endsWith(".txt", true)) cleanName else "$cleanName.md"
        return finalName to gateway.saveTtsSkillText(finalName, content)
    }

    fun readTtsSkillMarkdown(config: TtsModelConfig): String =
        gateway.readTtsSkillContent(config.skillFilePath, config.skillContent)

    fun updateTtsModelBufferAheadMinutes(modelConfigId: String, minutes: Int) {
        val clamped = minutes.coerceIn(1, MAX_TTS_BUFFER_MINUTES)
        state.update { st ->
            st.copy(
                aiModels = st.aiModels.map { m ->
                    if (m.id == modelConfigId && m.role == AiModelRole.TTS) {
                        m.copy(ttsConfig = m.ttsConfig.copy(bufferAheadMinutes = clamped))
                    } else m
                },
            )
        }
        persistence.persistActiveProfile()
    }

    fun availableBookTtsModels(resolveRuntime: (AiModelConfig) -> ResolvedAiModelRuntime?): List<AiModelConfig> {
        val st = state.value
        val localReady = localSynthesizer?.voices()?.any { it.installed } == true
        val localList = if (localReady) listOf(buildLocalPiperModelConfig()) else emptyList()
        if (st.translationSettings.offlineOnly) return localList
        val cloud = st.aiModels.filter { it.enabled && it.role == AiModelRole.TTS && resolveRuntime(it) != null }
        return cloud + localList
    }

    fun availableBookTtsVoices(ttsModelId: String): List<TtsVoice> {
        if (ttsModelId == LOCAL_PIPER_TTS_MODEL_ID) {
            return buildLocalPiperTtsVoices(localSynthesizer?.voices().orEmpty())
        }
        return voicesForTtsModel(state.value.ttsVoices, ttsModelId)
    }

    fun resolveLocalPiperPipeline(explicitVoiceEntityId: String? = null): ResolvedBookTtsPipeline? {
        val synth = localSynthesizer ?: return null
        val installed = synth.voices().filter { it.installed }
        if (installed.isEmpty()) return null
        val normalizedExplicit = explicitVoiceEntityId?.trim().orEmpty()
        val picked = installed.firstOrNull {
            it.id == normalizedExplicit || it.voiceKey.equals(normalizedExplicit, ignoreCase = true)
        } ?: installed.first()
        val model = buildLocalPiperModelConfig()
        val endpoint = TtsEndpointConfig(
            providerName = appStr(R.string.tts_piper_offline_provider, "Piper Offline"),
            baseUrl = "local://piper",
            apiKey = "",
            modelId = model.modelId,
            apiFormat = "local_piper",
            voiceId = picked.voiceKey,
            audioFormat = "wav",
            proxyLabel = "offline",
        )
        return ResolvedBookTtsPipeline(
            ttsModel = model,
            ttsEndpoint = endpoint,
            llmEndpoint = null,
            skillName = "",
            skillContent = "",
            chunkMinChars = model.ttsConfig.chunkMinChars,
            chunkMaxChars = model.ttsConfig.chunkMaxChars,
            bufferAheadMinutes = model.ttsConfig.bufferAheadMinutes,
            voice = buildLocalPiperTtsVoices(installed).firstOrNull { it.id == picked.id },
            effectiveVoiceLabel = picked.displayName,
            localSynthesizer = synth,
            localVoiceKey = picked.voiceKey,
        )
    }

    fun releaseLocalTts() {
        localSynthesizer?.release()
    }
}
