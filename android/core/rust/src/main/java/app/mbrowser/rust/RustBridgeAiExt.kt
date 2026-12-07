package app.mbrowser.rust

fun RustBridge.lookupBenchmarks(modelName: String, role: String): ModelBenchmarkDto =
    RustBridge.AiOps.lookupBenchmarks(modelName, role)

fun RustBridge.fetchBenchmarksOnline(
    modelName: String,
    role: String,
    baseUrl: String = "",
    proxyUri: String? = null,
): ModelBenchmarkDto = RustBridge.AiOps.fetchBenchmarksOnline(modelName, role, baseUrl, proxyUri)

fun RustBridge.translateChunks(payloadJson: String): TextTranslationBatchResponseDto =
    RustBridge.AiOps.translateChunks(payloadJson)

fun RustBridge.tokenizeSentencePiece(path: String, text: String): List<String> =
    RustBridge.AiOps.tokenizeSentencePiece(path, text)

fun RustBridge.decodeSentencePiece(path: String, pieces: List<String>): String =
    RustBridge.AiOps.decodeSentencePiece(path, pieces)

fun RustBridge.comicPages(path: String, cbr: Boolean): ComicPagesDto =
    RustBridge.AiOps.comicPages(path, cbr)

fun RustBridge.comicImage(path: String, cbr: Boolean, index: Int): ByteArray =
    RustBridge.AiOps.comicImage(path, cbr, index)

fun RustBridge.translateImageBlocks(payloadJson: String): ImageOverlayBatchResponseDto =
    RustBridge.AiOps.translateImageBlocks(payloadJson)

fun RustBridge.translateImageRedraw(payloadJson: String): ImageRedrawBatchResponseDto =
    RustBridge.AiOps.translateImageRedraw(payloadJson)

fun RustBridge.transcribeAudio(
    audioBytes: ByteArray,
    filename: String,
    modelJson: String,
    fallbackJson: String,
    maxRetries: Int,
): AsrResponseDto = RustBridge.AiOps.transcribeAudio(audioBytes, filename, modelJson, fallbackJson, maxRetries)

fun RustBridge.synthesizeSpeech(text: String, modelJson: String): TtsResponseDto =
    RustBridge.AiOps.synthesizeSpeech(text, modelJson)

fun RustBridge.runAgent(payloadJson: String, callback: AgentEventCallback): AgentTurnResponseDto =
    RustBridge.AiOps.runAgent(payloadJson, callback)

fun RustBridge.kotlinBenchmarkFallback(modelName: String, role: String): ModelBenchmarkDto =
    RustBridge.AiOps.kotlinBenchmarkFallback(modelName, role)
