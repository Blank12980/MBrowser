package app.mbrowser.engine

import android.webkit.MimeTypeMap

fun normalizeMimeTypesForPicker(raw: Array<String>?): List<String> {
    if (raw == null || raw.isEmpty()) return listOf("*/*")
    val mimeMap = MimeTypeMap.getSingleton()
    val out = linkedSetOf<String>()
    for (entry in raw) {
        for (part in entry.split(',')) {
            val token = part.trim().lowercase()
            if (token.isEmpty()) continue
            if (token == "*/*") return listOf("*/*")
            if (token.startsWith(".")) {
                val mapped = mimeMap.getMimeTypeFromExtension(token.removePrefix("."))
                if (!mapped.isNullOrBlank()) out.add(mapped)
            } else if ('/' in token) {
                out.add(token)
            }
        }
    }
    return if (out.isEmpty()) listOf("*/*") else out.toList()
}
