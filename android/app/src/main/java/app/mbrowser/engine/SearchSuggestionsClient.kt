package app.mbrowser.engine

import app.mbrowser.data.SearchEngineEntry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import java.net.URLEncoder

private const val MIN_QUERY_LEN = 2
private const val MAX_SUGGESTIONS = 6

/**
 * Fetches search engine autocomplete suggestions strictly via MBrowser's proxy-aware transport.
 * Returns empty results when disabled, in Incognito mode, or when the input looks like a URL.
 */
object SearchSuggestionsClient {
    private val json = Json { ignoreUnknownKeys = true }

    fun shouldQuery(
        query: String,
        enabled: Boolean,
        incognito: Boolean,
        engine: SearchEngineEntry,
    ): Boolean {
        if (!enabled || incognito) return false
        val trimmed = query.trim()
        if (trimmed.length < MIN_QUERY_LEN || looksLikeDirectUrl(trimmed)) return false
        return engine.suggestUrlTemplate.isNotBlank()
    }

    fun fetch(
        query: String,
        enabled: Boolean,
        incognito: Boolean,
        engine: SearchEngineEntry,
        proxyFetcher: (url: String) -> ByteArray?,
    ): List<String> {
        if (!shouldQuery(query, enabled, incognito, engine)) return emptyList()
        val encoded = URLEncoder.encode(query.trim(), Charsets.UTF_8.name())
        val suggestUrl = engine.buildSuggestUrl(encoded) ?: return emptyList()
        return runCatching {
            val bytes = proxyFetcher(suggestUrl) ?: return emptyList()
            parseSuggestions(bytes.toString(Charsets.UTF_8), query.trim())
        }.getOrDefault(emptyList())
    }

    fun parseSuggestions(rawJson: String, query: String): List<String> {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return emptyList()
        val root = runCatching { json.parseToJsonElement(trimmed) }.getOrNull() ?: return emptyList()
        val rawItems = extractSuggestionStrings(root)
        return rawItems
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals(query, ignoreCase = true) }
            .distinct()
            .take(MAX_SUGGESTIONS)
            .toList()
    }

    private fun JsonElement?.asSuggestionString(): String? =
        (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun extractSuggestionStrings(root: JsonElement): List<String> {
        val arr = root as? JsonArray ?: return emptyList()
        if (arr.isEmpty()) return emptyList()
        return when {
            arr.first() is JsonObject ->
                arr.mapNotNull { (it as? JsonObject)?.get("phrase").asSuggestionString() }
            arr.size >= 2 && arr[1] is JsonArray ->
                arr[1].jsonArray.mapNotNull { it.asSuggestionString() }
            arr.any { it is JsonObject } ->
                arr.mapNotNull { (it as? JsonObject)?.get("phrase").asSuggestionString() }
            else -> emptyList()
        }
    }

    internal fun looksLikeDirectUrl(trimmed: String): Boolean {
        if (trimmed.contains(' ')) return false
        val lower = trimmed.lowercase()
        if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("about:")) return true
        return '.' in trimmed && !trimmed.endsWith('.')
    }
}
