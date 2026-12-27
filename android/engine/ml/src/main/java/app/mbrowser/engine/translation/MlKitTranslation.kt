package app.mbrowser.engine.translation

import app.mbrowser.engine.ml.R
import app.mbrowser.engine.mlStr
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object MlKitTranslation {
    private val manager: RemoteModelManager by lazy { RemoteModelManager.getInstance() }

    fun allSupportedLanguageCodes(): List<String> = TranslateLanguage.getAllLanguages().sorted()

    suspend fun installedLanguages(): Set<String> = manager.getDownloadedModels(TranslateRemoteModel::class.java)
        .await().mapTo(mutableSetOf(TranslateLanguage.ENGLISH)) { it.language }

    suspend fun download(
        language: String,
        wifiOnly: Boolean = true,
        offlineOnly: Boolean = false,
        blockNetworkDownloads: Boolean = false,
    ) {
        check(!offlineOnly) {
            mlStr(R.string.ml_mlkit_offline, "ML Kit downloads are blocked in offline mode")
        }
        if (blockNetworkDownloads) {
            throw IOException(
                mlStr(R.string.ml_mlkit_proxy_blocked, "ML Kit downloads cannot use the active proxy or Kill Switch"),
            )
        }
        val conditions = DownloadConditions.Builder().apply { if (wifiOnly) requireWifi() }.build()
        val model = TranslateRemoteModel.Builder(languageTag(language)).build()
        manager.download(model, conditions).await()
    }

    suspend fun delete(language: String) {
        manager.deleteDownloadedModel(TranslateRemoteModel.Builder(languageTag(language)).build()).await()
    }

    suspend fun translate(blocks: List<TranslationBlock>, target: String): List<String> {
        val destination = languageTag(target)
        val available = installedLanguages()
        val translators = mutableMapOf<String, Translator>()
        val identifier = LanguageIdentification.getClient()
        try {
            return blocks.map { block ->
                currentCoroutineContext().ensureActive()
                if (block.text.isBlank()) return@map block.text
                val tag = if (block.sourceLanguage == "und" || block.sourceLanguage.isBlank()) {
                    identifier.identifyLanguage(block.text).await()
                } else block.sourceLanguage
                check(tag != "und") {
                    mlStr(
                        R.string.ml_mlkit_und,
                        "Could not detect source language. Select it in translation settings.",
                    )
                }
                val source = languageTag(tag)
                if (source == destination) return@map block.text
                val missing = setOf(source, destination) - available
                check(missing.isEmpty()) {
                    mlStr(R.string.ml_mlkit_missing_packs, "Download ML Kit language packs: %1\$s", missing.joinToString())
                }
                val translator = translators.getOrPut(source) {
                    Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(source)
                        .setTargetLanguage(destination).build())
                }
                translator.translate(block.text).await()
            }
        } finally {
            translators.values.forEach { it.close() }
            identifier.close()
        }
    }

    private fun languageTag(language: String): String =
        TranslateLanguage.fromLanguageTag(language)
            ?: error(mlStr(R.string.ml_mlkit_lang_unavail, "Language %1\$s is unavailable in ML Kit", language))
}

suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { continuation ->
    addOnCompleteListener({ it.run() }) {
        when {
            it.isCanceled -> continuation.cancel()
            it.isSuccessful -> continuation.resume(it.result)
            else -> continuation.resumeWithException(
                it.exception ?: IllegalStateException(mlStr(R.string.ml_mlkit_op_failed, "ML Kit operation failed")),
            )
        }
    }
}
