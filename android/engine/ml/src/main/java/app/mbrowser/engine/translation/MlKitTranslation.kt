package app.mbrowser.engine.translation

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
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object MlKitTranslation {
    private val manager = RemoteModelManager.getInstance()

    fun allSupportedLanguageCodes(): List<String> = TranslateLanguage.getAllLanguages().sorted()

    suspend fun installedLanguages(): Set<String> = manager.getDownloadedModels(TranslateRemoteModel::class.java)
        .await().mapTo(mutableSetOf(TranslateLanguage.ENGLISH)) { it.language }

    suspend fun download(language: String, wifiOnly: Boolean = true) {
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
                val tag = if (block.sourceLanguage == "und") identifier.identifyLanguage(block.text).await() else block.sourceLanguage
                check(tag != "und") { "Не удалось определить исходный язык. Выберите его в настройках перевода." }
                val source = languageTag(tag)
                if (source == destination) return@map block.text
                val missing = setOf(source, destination) - available
                check(missing.isEmpty()) { "Загрузите языковые пакеты ML Kit: ${missing.joinToString()}" }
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
        TranslateLanguage.fromLanguageTag(language) ?: error("Язык ${language} недоступен в ML Kit")
}

suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { continuation ->
    addOnCompleteListener({ it.run() }) {
        when {
            it.isCanceled -> continuation.cancel()
            it.isSuccessful -> continuation.resume(it.result)
            else -> continuation.resumeWithException(it.exception ?: IllegalStateException("Операция ML Kit завершилась ошибкой"))
        }
    }
}
