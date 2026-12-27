package app.mbrowser.engine.sts

import app.mbrowser.engine.book.LOCAL_PIPER_VOICE_DMITRI
import app.mbrowser.engine.book.LOCAL_PIPER_VOICE_IRINA
import app.mbrowser.engine.book.LocalTtsSynthesizer
import app.mbrowser.engine.book.LocalTtsVoiceInfo
import app.mbrowser.engine.book.TtsSynthesisResult
import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import app.mbrowser.engine.translation.OfflineMlRuntimePool
import app.mbrowser.engine.translation.TranslationModelStore
import app.mbrowser.rust.AiRequestTelemetryDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Local Piper TTS synthesizer wrapping [SpeechSession] + [Piper] for offline book & PDF narration.
 */
class PiperLocalTtsSynthesizer(
    private val store: TranslationModelStore,
) : LocalTtsSynthesizer {
    private val mutex = Mutex()
    private val lifecycleLock = Any()
    private var inFlightCount = 0
    private var pendingRelease = false
    private var loadedVoiceKey: String? = null
    private var loadedSession: SpeechSession? = null
    private var loadedPiper: Piper? = null
    private var loadedLeaseRelease: (() -> Unit)? = null

    override fun voices(): List<LocalTtsVoiceInfo> = listOf(
        LocalTtsVoiceInfo(
            id = LOCAL_PIPER_VOICE_DMITRI,
            voiceKey = "dmitri",
            packageId = "sts-dmitri",
            displayName = mlStr(R.string.ml_piper_dmitri, "Dmitri (offline)"),
            language = "ru",
            installed = store.installedPath("sts-dmitri") != null,
        ),
        LocalTtsVoiceInfo(
            id = LOCAL_PIPER_VOICE_IRINA,
            voiceKey = "irina",
            packageId = "sts-irina",
            displayName = mlStr(R.string.ml_piper_irina, "Irina (offline)"),
            language = "ru",
            installed = store.installedPath("sts-irina") != null,
        ),
    )

    override fun isVoiceReady(voiceKey: String): Boolean {
        val pkgId = packageIdFor(voiceKey) ?: return false
        return store.installedPath(pkgId) != null
    }

    override suspend fun synthesizeWav(
        text: String,
        voiceKey: String,
        shouldCancel: () -> Boolean,
        onAudioChunk: (bytes: ByteArray, length: Int) -> Unit,
    ): Result<TtsSynthesisResult> = withContext(Dispatchers.IO) {
        val startedMs = System.currentTimeMillis()
        try {
            currentCoroutineContext().ensureActive()
            if (shouldCancel()) throw CancellationException(mlStr(R.string.ml_piper_cancelled, "Narration cancelled"))
            val resolvedKey = resolveVoiceKey(voiceKey)
            val wav = mutex.withLock {
                if (shouldCancel()) throw CancellationException(mlStr(R.string.ml_piper_cancelled, "Narration cancelled"))
                runSynthesize(resolvedKey, text, shouldCancel)
            }
            if (shouldCancel()) throw CancellationException(mlStr(R.string.ml_piper_cancelled, "Narration cancelled"))
            onAudioChunk(wav, wav.size)
            val totalMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)
            Result.success(
                TtsSynthesisResult(
                    audioBytes = wav,
                    mimeType = "audio/wav",
                    fileExtension = "wav",
                    telemetryLog = AiRequestTelemetryDto(
                        id = UUID.randomUUID().toString(),
                        timestampMs = startedMs,
                        feature = "book_tts",
                        provider = mlStr(R.string.ml_piper_provider, "Local Piper"),
                        modelName = "ru_RU-$resolvedKey-medium",
                        role = "TTS",
                        status = "ok",
                        proxyUsed = "offline",
                        promptTextBlocks = listOf(text.take(PROMPT_PREVIEW_LIMIT)),
                        responsePreview = "${wav.size} B WAV",
                        totalDurationMs = totalMs,
                    ),
                ),
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: IllegalArgumentException) {
            Result.failure(err)
        } catch (err: IllegalStateException) {
            Result.failure(err)
        } catch (err: java.io.IOException) {
            Result.failure(err)
        } catch (err: ai.onnxruntime.OrtException) {
            Result.failure(err)
        } catch (err: org.json.JSONException) {
            Result.failure(err)
        }
    }

    private fun runSynthesize(resolvedKey: String, text: String, shouldCancel: () -> Boolean): ByteArray {
        val piper = acquireLoadedPiper(resolvedKey)
        return try {
            val pcm = piper.synthesizeNative(text, shouldCancel)
            pcmBytes(pcm, wav = true, sampleRate = piper.sampleRate)
        } finally {
            synchronized(lifecycleLock) {
                inFlightCount--
                if (pendingRelease && inFlightCount == 0) releaseLocked()
            }
        }
    }

    private fun acquireLoadedPiper(resolvedKey: String): Piper = synchronized(lifecycleLock) {
        inFlightCount++
        var acquired = false
        try {
            ensureLoadedLocked(resolvedKey).also { acquired = true }
        } finally {
            if (!acquired) {
                inFlightCount--
                if (pendingRelease && inFlightCount == 0) releaseLocked()
            }
        }
    }

    override fun release() {
        synchronized(lifecycleLock) {
            if (inFlightCount > 0) {
                pendingRelease = true
            } else {
                releaseLocked()
            }
        }
    }

    private fun releaseLocked() {
        pendingRelease = false
        runCatching { loadedSession?.close() }
        loadedSession = null
        loadedPiper = null
        loadedVoiceKey = null
        runCatching { loadedLeaseRelease?.invoke() }
        loadedLeaseRelease = null
    }

    private fun resolveVoiceKey(requested: String): String {
        val clean = requested.trim().lowercase().removePrefix("piper:")
        if (clean in SUPPORTED_VOICES && isVoiceReady(clean)) return clean
        return voices().firstOrNull { it.installed }?.voiceKey ?: clean.ifBlank { "dmitri" }
    }

    private fun ensureLoadedLocked(voiceKey: String): Piper {
        val existing = loadedPiper
        if (existing != null && loadedVoiceKey == voiceKey) return existing
        releaseLocked()
        val pkgId = requireNotNull(packageIdFor(voiceKey)) {
            mlStr(R.string.ml_piper_unknown, "Unknown Piper voice: %1\$s", voiceKey)
        }
        val (dir, leaseRelease) = store.leaseInstalledPath(pkgId)
            ?: error(
                mlStr(
                    R.string.ml_piper_install,
                    "Install Russian Piper voice \"%1\$s\" in the model catalog",
                    voiceKey,
                ),
            )
        var session: SpeechSession? = null
        var completed = false
        return try {
            OfflineMlRuntimePool.tryEvictIdle()
            val modelFile = File(dir, "ru_RU-$voiceKey-medium.onnx")
            session = SpeechSession(modelFile)
            val piper = Piper(session, modelFile)
            loadedVoiceKey = voiceKey
            loadedSession = session
            loadedPiper = piper
            loadedLeaseRelease = leaseRelease
            completed = true
            piper
        } finally {
            if (!completed) {
                runCatching { session?.close() }
                releaseLocked()
                runCatching { leaseRelease() }
            }
        }
    }

    private fun packageIdFor(voiceKey: String): String? = when (voiceKey.trim().lowercase().removePrefix("piper:")) {
        "dmitri" -> "sts-dmitri"
        "irina" -> "sts-irina"
        else -> null
    }

    private companion object {
        val SUPPORTED_VOICES = setOf("dmitri", "irina")
        const val PROMPT_PREVIEW_LIMIT = 180
    }
}
