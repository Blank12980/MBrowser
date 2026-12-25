package app.mbrowser.engine

/**
 * Redacts authorization headers, JWTs, known API key prefixes, and sensitive query parameters
 * from untrusted page/document text, error messages, and proxy telemetry labels.
 */
object AgentSecretRedactor {
    private val AUTH_HEADER_REGEX = Regex("""(?i)\b(Bearer|Basic)\s+[A-Za-z0-9\-._~+/]+=*""")
    private val JWT_REGEX = Regex("""\beyJ[A-Za-z0-9_-]{4,}\.eyJ[A-Za-z0-9_-]{4,}\.[A-Za-z0-9_-]{4,}\b""")
    private val API_KEY_REGEX = Regex("""\b(?:sk-|AIza|ghp_|gho_|AKIA|xox[baprs]-)[A-Za-z0-9_-]{12,}""")
    private val SENSITIVE_QUERY_REGEX = Regex(
        """(?i)([?&#](?:token|key|secret|auth|password|passwd|session|sig|access_token|api_key)=)[^&#\s"'()]+""",
    )
    private val URL_USERINFO_REGEX = Regex("""([a-zA-Z][a-zA-Z0-9+.-]*://)([^/\s?#]+)@""")
    private val THINK_TAG_REGEX = Regex("""(?i)<(/?)think>""")
    private val CONTROL_TOKEN_REGEX = Regex(
        """(?i)<\|im_start\|>|<\|im_end\|>|<\|eot_id\|>|<\|start_header_id\|>|<\|end_header_id\|>|""" +
            """<start_of_turn>|<end_of_turn>|<\|end\|>|<\|assistant\|>|<\|user\|>|<\|system\|>|""" +
            """<s>|</s>|\[INST]|\[/INST]|<\|""",
    )

    fun redactSecrets(input: String): String {
        if (input.isEmpty()) return input
        return input
            .replace(URL_USERINFO_REGEX) { "${it.groupValues[1]}[REDACTED]@" }
            .replace(AUTH_HEADER_REGEX) { "${it.groupValues[1]} [REDACTED]" }
            .replace(JWT_REGEX, "[REDACTED_JWT]")
            .replace(API_KEY_REGEX, "[REDACTED_KEY]")
            .replace(SENSITIVE_QUERY_REGEX) { "${it.groupValues[1]}[REDACTED]" }
    }

    fun scrubProxyUserInfo(proxyUri: String): String {
        val trimmed = proxyUri.trim()
        if (trimmed.isEmpty()) return trimmed
        return trimmed.replace(URL_USERINFO_REGEX) { "${it.groupValues[1]}" }
    }

    fun neutralizeModelControlTokens(input: String): String {
        if (input.isEmpty()) return input
        return redactSecrets(input)
            .replace(CONTROL_TOKEN_REGEX, "[TAG]")
            .replace(THINK_TAG_REGEX) { "<${it.groupValues[1]} think>" }
    }
}
