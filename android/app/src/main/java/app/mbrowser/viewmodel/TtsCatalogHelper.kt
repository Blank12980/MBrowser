package app.mbrowser.viewmodel

import android.net.Uri
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.TtsModelConfig
import app.mbrowser.data.TtsVoice

class TtsCatalogHelper internal constructor(
    private val state: UiStateHolder,
    private val persistence: ProfilePersistencePort,
    private val gateway: AiModelsGateway,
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
            st.copy(ttsVoices = nextVoices, aiModels = nextModels, statusBanner = "Голос «${saved.name}» сохранён")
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
            st.copy(ttsVoices = nextVoices, aiModels = nextModels, statusBanner = "Голос удалён")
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
}
