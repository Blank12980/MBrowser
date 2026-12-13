package app.mbrowser.rust

/**
 * Dedicated JNI bridge for Rust speech/G2P helpers so [RustBridge] remains within Detekt's method budget.
 */
object RustSpeechBridge {
    /**
     * Converts Russian/mixed text into Piper IPA phoneme symbols using the native Rust G2P engine,
     * or returns null if the native library is unavailable (e.g., JVM-only unit tests).
     */
    fun russianToIpa(text: String): String? {
        if (!RustBridge.isNativeLoaded) return null
        return runCatching { nativeRussianToIpa(text) }.getOrNull()
    }

    private external fun nativeRussianToIpa(text: String): String
}
