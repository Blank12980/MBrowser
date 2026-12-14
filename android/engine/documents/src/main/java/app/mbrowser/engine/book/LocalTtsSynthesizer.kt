package app.mbrowser.engine.book

import app.mbrowser.data.AiModelConfig
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.TtsModelConfig
import app.mbrowser.data.TtsVoice
import app.mbrowser.engine.docStr
import app.mbrowser.engine.documents.R

const val LOCAL_PIPER_TTS_MODEL_ID = "local-piper-tts"
const val LOCAL_PIPER_VOICE_DMITRI = "piper:dmitri"
const val LOCAL_PIPER_VOICE_IRINA = "piper:irina"
private const val LOCAL_PIPER_CHUNK_MIN_CHARS = 220
private const val LOCAL_PIPER_CHUNK_MAX_CHARS = 460
private const val LOCAL_PIPER_MODEL_PRIORITY = 999

data class LocalTtsVoiceInfo(
    val id: String,
    val voiceKey: String,
    val packageId: String,
    val displayName: String,
    val language: String,
    val installed: Boolean,
)

/**
 * Offline neural TTS interface living in `:engine:documents` and implemented by `:engine:ml`
 * so [BookTtsPipelineOrchestrator] can synthesize audiobooks & PDFs locally without circular module dependencies.
 */
interface LocalTtsSynthesizer {
    fun voices(): List<LocalTtsVoiceInfo>

    fun isVoiceReady(voiceKey: String): Boolean

    suspend fun synthesizeWav(
        text: String,
        voiceKey: String,
        shouldCancel: () -> Boolean = { false },
        onAudioChunk: (bytes: ByteArray, length: Int) -> Unit = { _, _ -> },
    ): Result<TtsSynthesisResult>

    fun release()
}

fun buildLocalPiperModelConfig(): AiModelConfig = AiModelConfig(
    id = LOCAL_PIPER_TTS_MODEL_ID,
    modelId = "vits-piper-ru",
    displayName = docStr(R.string.doc_piper_title, "Piper · Offline"),
    apiKeyId = LOCAL_PIPER_TTS_MODEL_ID,
    role = AiModelRole.TTS,
    priority = LOCAL_PIPER_MODEL_PRIORITY,
    enabled = true,
    ttsConfig = TtsModelConfig(
        apiFormat = "local_piper",
        voiceId = "dmitri",
        defaultVoiceEntityId = LOCAL_PIPER_VOICE_DMITRI,
        audioFormat = "wav",
        chunkMinChars = LOCAL_PIPER_CHUNK_MIN_CHARS,
        chunkMaxChars = LOCAL_PIPER_CHUNK_MAX_CHARS,
    ),
)

fun buildLocalPiperTtsVoices(voices: List<LocalTtsVoiceInfo>): List<TtsVoice> =
    voices.filter { it.installed }.map { info ->
        TtsVoice(
            id = info.id,
            name = info.displayName,
            description = docStr(
                R.string.doc_piper_voice_desc,
                "Offline Piper voice (22 kHz WAV, no internet required)",
            ),
            voiceId = info.voiceKey,
            supportedModelIds = listOf(LOCAL_PIPER_TTS_MODEL_ID),
        )
    }
