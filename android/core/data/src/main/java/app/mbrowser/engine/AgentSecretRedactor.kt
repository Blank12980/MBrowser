package app.mbrowser.engine

/**
 * Redacts authorization headers, cookies, PEM private keys, JWT/JWE tokens, known API key prefixes,
 * and sensitive query parameters from untrusted page/document text, error messages, and proxy telemetry labels.
 */
object AgentSecretRedactor {
    private val PEM_KEY_REGEX = Regex(
        """-----BEGIN [A-Z0-9 ]{0,48}PRIVATE KEY-----[\s\S]*?(?:-----END [A-Z0-9 ]{0,48}PRIVATE KEY-----|$)""",
    )
    private val SENSITIVE_HEADER_REGEX = Regex(
        """(?im)(^|[\r\n;,])[ \t]*(Cookie|Set-Cookie|X-API-Key|X-Auth-Token):[^\r\n]*""",
    )
    private val AUTH_HEADER_REGEX = Regex(
        """(?i)\b(Bearer|Basic|Token|Digest)\s+[A-Za-z0-9\-._~+/=,:"]+""",
    )
    private val JWE_REGEX = Regex(
        """\beyJ[A-Za-z0-9_-]{4,}\.eyJ[A-Za-z0-9_-]{4,}\.[A-Za-z0-9_-]*\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\b""",
    )
    private val JWT_REGEX = Regex("""\beyJ[A-Za-z0-9_-]{4,}\.eyJ[A-Za-z0-9_-]{4,}\.[A-Za-z0-9_-]{4,}\b""")
    private val API_KEY_REGEX = Regex(
        """\b(?:sk-|sk_live_|rk_live_|AIza|ghp_|gho_|ghs_|ghu_|ghr_|github_pat_|glpat-|""" +
            """AKIA|ASIA|hf_|pplx-|gsk_|ya29\.|xox[baprs]-)[A-Za-z0-9_.-]{12,}""",
    )
    private val SENSITIVE_QUERY_REGEX = Regex(
        """(?i)([?&#](?:token|key|secret|auth|password|passwd|pwd|pass|session|session_id|sid|csrf|""" +
            """sig|jwt|access_token|id_token|refresh_token|auth_token|api_key|apikey|client_secret|code|""" +
            """x-amz-signature|x-amz-security-token)=)[^&#\s"'()]+""",
    )
    private val URL_USERINFO_REGEX = Regex(
        """([a-zA-Z][a-zA-Z0-9+.-]*://)(?:[^/\s?#"'<>]+:[^\s?#"'<>]*|[^/\s?#"'<>]+)@""",
    )
    private val THINK_TAG_REGEX = Regex("""(?i)<(/?)think>""")
    private val CONTROL_TOKEN_REGEX = Regex(
        """(?i)<\|im_start\|>|<\|im_end\|>|<\|eot_id\|>|<\|start_header_id\|>|<\|end_header_id\|>|""" +
            """<\|begin_of_text\|>|<\|end_of_text\|>|<\|finetune_right_pad_id\|>|<\|python_tag\|>|""" +
            """<\|endoftext\|>|<\|object_ref_start\|>|<\|object_ref_end\|>|<\|box_start\|>|<\|box_end\|>|""" +
            """<\|quad_start\|>|<\|quad_end\|>|<\|vision_start\|>|<\|vision_end\|>|""" +
            """<\|tool_calls_begin\|>|<\|tool_calls_end\|>|<\|tool_call_begin\|>|<\|tool_call_end\|>|<\|tool_sep\|>|""" +
            """<｜begin▁of▁sentence｜>|<｜end▁of▁sentence｜>|<｜User｜>|<｜Assistant｜>|""" +
            """<start_of_turn>|<end_of_turn>|<\|end\|>|<\|assistant\|>|<\|user\|>|<\|system\|>|""" +
            """</?tool_call>|</?tool_response>|\[AVAILABLE_TOOLS]|\[/AVAILABLE_TOOLS]|""" +
            """\[TOOL_CALLS]|\[TOOL_RESULTS]|\[/TOOL_RESULTS]|<s>|</s>|\[INST]|\[/INST]|<\|""",
    )

    fun redactSecrets(input: String): String {
        if (input.isEmpty()) return input
        return input
            .replace(PEM_KEY_REGEX, "[REDACTED_PRIVATE_KEY]")
            .replace(URL_USERINFO_REGEX) { "${it.groupValues[1]}[REDACTED]@" }
            .replace(SENSITIVE_HEADER_REGEX) { "${it.groupValues[1]}${it.groupValues[2]}: [REDACTED]" }
            .replace(AUTH_HEADER_REGEX) { "${it.groupValues[1]} [REDACTED]" }
            .replace(JWE_REGEX, "[REDACTED_JWT]")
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
