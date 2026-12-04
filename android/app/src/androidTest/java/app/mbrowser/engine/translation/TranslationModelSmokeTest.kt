package app.mbrowser.engine.translation

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.filters.SmallTest
import app.mbrowser.data.PageTranslationCache
import app.mbrowser.engine.LocalDocumentSource
import app.mbrowser.engine.PdfTextExtractor
import app.mbrowser.engine.openPdfViewer
import app.mbrowser.engine.ocr.NormalizedRect
import app.mbrowser.engine.ocr.OcrEngineManager
import app.mbrowser.rust.TranslatedBlockResultDto
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class TranslationModelSmokeTest {
    @SmallTest
    @Test
    fun catalogContainsAllTinyDirections() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val models = TranslationModelStore(context).packages.filter { it.runtime == "tflite" }
        assertEquals(25, models.size)
        assertEquals(25, models.map { it.source to it.target }.toSet().size)
        assertTrue(models.all { model -> model.files.any { it.name == "model.tflite" && it.sha256.length == 64 } })
    }

    @SmallTest
    @Test
    fun rustSchedulerPreservesBlockOrderAcrossBudgetBoundaries() {
        assertEquals(listOf(0..1, 2..2, 3..4), translationWindows(longArrayOf(2, 3, 8, 1, 2), 8, 3))
        val blocks = listOf(TranslationBlock("a", "Hello"), TranslationBlock("b", "Good morning"))
        assertEquals(listOf("a", "b"), boundedTranslationBatches(blocks, 1).map { it.single().originalId })
        val bound = TranslationBlock("c", "Caption", imageGroup = "image", source =
            TranslationSourceRef("document", "page", TranslationSourceKind.RASTER, "private-locator"),
            region = NormalizedRect(.1f, .1f, .5f, .2f))
        assertEquals("c", boundedTranslationBatches(listOf(bound), 1).single().single().originalId)
        val encoded = app.mbrowser.rust.RustBridge.json.encodeToString(TranslationBlock.serializer(), bound)
        assertTrue(encoded, "private-locator" !in encoded && "region" !in encoded)
    }

    @Test
    fun translatesEnglishWithAnInstalledModel() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val modelPath = InstrumentationRegistry.getArguments().getString("modelDirectory")
        org.junit.Assume.assumeNotNull(modelPath)
        val modelId = InstrumentationRegistry.getArguments().getString("modelId", "opus-mt_tiny_eng-rus")
        val model = TranslationModelStore(instrumentation.targetContext).packages.first { it.id == modelId }
        val source = model.source.ifBlank { "en" }
        val target = model.target.ifBlank { "ru" }
        val fixture = mapOf("en" to "Good morning!", "ja" to "おはようございます。",
            "ko" to "좋은 아침입니다.", "zh" to "早上好！")
        val text = fixture[source] ?: error("Missing sample for $source")
        ModelTranslator.open(model, File(checkNotNull(modelPath))) {}.use { decoder ->
            val output = decoder.translate(listOf(TranslationBlock("hello", text, source), TranslationBlock("again", text, source)), target)
            assertEquals(2, output.size)
            assertTrue("Expected Russian translation, got: $output", output.all { value ->
                value.any { it in 'А'..'я' || it == 'ё' }
            })
        }
    }

    @Test
    fun installedTinyTranslatesSourceBoundDocumentWindow() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val modelPath = InstrumentationRegistry.getArguments().getString("modelDirectory")
        org.junit.Assume.assumeNotNull(modelPath)
        val store = TranslationModelStore(context)
        val model = store.packages.single { it.id == "opus-mt_tiny_eng-rus" }
        val directory = File(checkNotNull(modelPath))
        org.junit.Assume.assumeTrue(File(directory, "model.tflite").isFile)
        val alreadyInstalled = store.installed(model)
        val archive = File.createTempFile("translation-test", ".zip", context.cacheDir)
        try {
            if (!alreadyInstalled) {
                ZipOutputStream(archive.outputStream()).use { zip ->
                    for (file in model.files) {
                        zip.putNextEntry(ZipEntry(file.name))
                        File(directory, file.name).inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
                store.importZip(model.id, archive.inputStream()) { }
            }
            val cache = PageTranslationCache(readDisk = { _, _ -> byteArrayOf() }, writeDisk = { _, _, _, _ -> })
            val blocks = listOf("Good morning!", "Where is the station?").mapIndexed { index, text ->
                TranslationBlock("node-$index", text, "en", source =
                    TranslationSourceRef("document", "viewport", TranslationSourceKind.DOM, "node-$index"))
            }
            val translated = TranslationEngine(cache, store).translate(blocks, "ru", TranslationEngineKind.MARIAN,
                TranslationSettings(modelId = model.id), cache.pageKey("fixture", "local", "local", "ru", null))
            assertEquals(blocks.map { it.id }, translated.blocks.map { it.id })
            assertTrue(translated.blocks.all { block -> block.translatedText.any { it in 'А'..'я' } })
        } finally {
            archive.delete()
            if (!alreadyInstalled && store.installed(model)) store.delete(model.id)
        }
    }

    @Test
    fun allTinyModelsTranslateWhenSeeded() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val path = InstrumentationRegistry.getArguments().getString("tinyDirectory")
        org.junit.Assume.assumeNotNull(path)
        val root = File(checkNotNull(path))
        val samples = mapOf(
            "en" to "Good morning. Where is the train station?",
            "fr" to "Bonjour. Où est la gare?",
            "ko" to "안녕하세요. 기차역은 어디에 있나요?",
            "de" to "Guten Morgen. Wo ist der Bahnhof?",
            "it" to "Buongiorno. Dov'è la stazione?",
            "nl" to "Goedemorgen. Waar is het station?",
            "ru" to "Доброе утро. Где вокзал?",
            "ar" to "صباح الخير. أين محطة القطار؟",
            "zh" to "早上好。火车站在哪里？",
            "ca" to "Bon dia. On és l'estació?",
            "es" to "Buenos días. ¿Dónde está la estación?",
            "el" to "Καλημέρα. Πού είναι ο σταθμός;",
            "tr" to "Günaydın. Tren istasyonu nerede?",
        )
        val models = TranslationModelStore(instrumentation.targetContext).packages.filter { it.runtime == "tflite" }
        for (model in models) {
            val text = samples.getValue(model.source)
            ModelTranslator.open(model, File(root, model.id)) {}.use { decoder ->
                val result = decoder.translate(listOf(TranslationBlock("test", text, model.source)), model.target).single()
                assertTrue("${model.id} returned $result", result.any(Char::isLetter) && result != text)
                android.util.Log.i("MBrowserTranslationTest", "${model.source} -> ${model.target}: $result")
            }
        }
    }

    @Test
    fun mlKitTranslatesAfterLanguagePackDownload() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("downloadMlKit") == "true")
        withTimeout(100_000) {
            if ("ru" !in MlKitTranslation.installedLanguages()) MlKitTranslation.download("ru", wifiOnly = false)
            val blocks = listOf(TranslationBlock("1", "Good morning!", "en"), TranslationBlock("2", "Where is the station?", "en"))
            val output = MlKitTranslation.translate(blocks, "ru")
            assertEquals(2, output.size)
            assertTrue(output.toString(), output.all { text -> text.any { it in 'А'..'я' } })
        }
    }

    @Test
    fun mangaOcrRecognizesJapanesePixelsWhenSeeded() = runBlocking {
        val directory = InstrumentationRegistry.getArguments().getString("mangaDirectory")
        org.junit.Assume.assumeNotNull(directory)
        val image = Bitmap.createBitmap(340, 100, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(image)
            canvas.drawColor(Color.WHITE)
            canvas.drawText("こんにちは", 22f, 74f, Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 54f })
            val lines = mangaOcr(image, listOf(NormalizedRect(0f, 0f, 1f, 1f)), File(checkNotNull(directory)))
            assertTrue(lines.toString(), lines.any { it.text.any { char -> char in '\u3041'..'\u30ff' } })
        } finally {
            image.recycle()
        }
    }

    @Test
    fun comicDetectorFindsTextInsideASyntheticBubbleWhenSeeded() = runBlocking {
        val directory = InstrumentationRegistry.getArguments().getString("comicDirectory")
        org.junit.Assume.assumeNotNull(directory)
        val image = Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(image)
            canvas.drawColor(Color.LTGRAY)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
            canvas.drawOval(115f, 155f, 530f, 445f, paint)
            paint.color = Color.WHITE
            canvas.drawOval(121f, 161f, 524f, 439f, paint)
            paint.color = Color.BLACK
            paint.textSize = 55f
            canvas.drawText("HELLO!", 224f, 320f, paint)
            val detections = detectComicRegions(image, File(checkNotNull(directory)))
            assertTrue(detections.toString(), comicRecognitionAreas(detections).any { it.left < .5f && it.right > .5f && it.bottom > .4f })
        } finally {
            image.recycle()
        }
    }

    @Test
    fun inpaintingPreservesDimensionsAndRepairsAnOpaqueMask() = runBlocking {
        val image = Bitmap.createBitmap(180, 80, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(image)
            canvas.drawColor(Color.WHITE)
            canvas.drawRect(42f, 25f, 100f, 48f, Paint().apply { color = Color.BLACK })
            val lama = InstrumentationRegistry.getArguments().getString("lamaDirectory")?.let(::File)
            val modes = listOf(TranslationRetouch.FILL, TranslationRetouch.TELEA, TranslationRetouch.NAVIER_STOKES) +
                if (lama != null) listOf(TranslationRetouch.LAMA) else emptyList()
            for (mode in modes) TranslationRetouching(mode, lama).use { retoucher ->
                val output = checkNotNull(retoucher.restore(image)) { "No inpainting result for $mode" }
                try {
                    assertEquals(image.width, output.width)
                    assertEquals(image.height, output.height)
                    assertTrue(mode.name, Color.red(output.getPixel(80, 35)) > 150)
                } finally {
                    output.recycle()
                }
            }
        } finally {
            image.recycle()
        }
    }

    @Test
    fun epubExportPreservesInlineMarkupAndSkipsCode() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val container = ByteArrayOutputStream()
        ZipOutputStream(container).use { zip ->
            zip.putNextEntry(ZipEntry("OPS/part.xhtml"))
            zip.write("""<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Hello <em>friend</em>!</p><code>return</code></body></html>""".encodeToByteArray())
            zip.closeEntry()
        }
        val destination = File.createTempFile("translation-test", ".epub", context.cacheDir)
        try {
            translatePackagedDocument(context, LocalDocumentSource("test.epub", bytes = container.toByteArray()), destination) {
                assertEquals(listOf("Hello", "friend"), it.map { block -> block.text })
                it.zip(listOf("Привет", "друг")).map { (block, output) -> TranslatedBlockResultDto(block.id, output) }
            }
            ZipFile(destination).use { zip ->
                assertEquals("mimetype", zip.entries().nextElement().name)
                val rendered = zip.getInputStream(zip.getEntry("OPS/part.xhtml")).bufferedReader().use { it.readText() }
                assertTrue(rendered.contains("<em>друг</em>"))
                assertTrue(rendered.contains("<code>return</code>"))
            }
        } finally {
            destination.delete()
        }
    }

    @Test
    fun docxExportPreservesTableAndFormatting() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val container = ByteArrayOutputStream()
        ZipOutputStream(container).use { zip ->
            zip.putNextEntry(ZipEntry("word/document.xml"))
            zip.write("""<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:tbl><w:tr><w:tc><w:p><w:r><w:rPr><w:b/></w:rPr><w:t>Hello</w:t></w:r></w:p></w:tc></w:tr></w:tbl></w:body></w:document>""".encodeToByteArray())
            zip.closeEntry()
        }
        val output = File.createTempFile("translation-test", ".docx", context.cacheDir)
        try {
            translatePackagedDocument(context, LocalDocumentSource("test.docx", bytes = container.toByteArray()), output) { blocks ->
                assertEquals("Hello", blocks.single().text)
                listOf(TranslatedBlockResultDto(blocks.single().id, "Привет"))
            }
            ZipFile(output).use { zip ->
                val xml = zip.getInputStream(zip.getEntry("word/document.xml")).bufferedReader().use { it.readText() }
                assertTrue(xml, listOf("<w:tbl>", "<w:b", "<w:t>Привет</w:t>").all(xml::contains))
            }
        } finally {
            output.delete()
        }
    }

    @Test
    fun exportedVectorPdfHasSelectableTranslatedText() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        PDFBoxResourceLoader.init(context)
        val bytes = ByteArrayOutputStream()
        PDDocument().use { model ->
            val page = PDPage()
            model.addPage(page)
            PDPageContentStream(model, page).use { canvas ->
                canvas.beginText()
                canvas.setFont(PDType1Font.HELVETICA, 20f)
                canvas.newLineAtOffset(30f, 550f)
                canvas.showText("Good morning")
                canvas.endText()
            }
            model.save(bytes)
        }
        val input = LocalDocumentSource("hello.pdf", bytes = bytes.toByteArray())
        val destination = File.createTempFile("translation-test", ".pdf", context.cacheDir)
        try {
            exportTranslatedPdf(context, input, null, destination, raster = false) { bitmap, layer ->
                check(bitmap == null) { "Unexpected raster fallback" }
                val regions = layer.nativeTranslationRegions()
                PdfPageTranslation(regions, emptyList(), regions.associate { it.block.id to "Доброе утро" })
            }
            val output = LocalDocumentSource("translated.pdf", path = destination.absolutePath)
            assertEquals("Доброе утро", PdfTextExtractor.extractPageTextLayer(context, output, 0).plainText)
            assertEquals("Good morning", PdfTextExtractor.extractPageTextLayer(context, input, 0).plainText)
        } finally {
            destination.delete()
        }
    }

    @Test
    fun mixedPdfPreservesVectorsAndMakesTranslatedImageTextSearchable() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        PDFBoxResourceLoader.init(context)
        val bytes = ByteArrayOutputStream()
        PDDocument().use { input ->
            val page = PDPage()
            input.addPage(page)
            page.annotations.add(PDAnnotationLink())
            val image = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(Color.WHITE)
                PDPageContentStream(input, page).use { canvas ->
                    canvas.addRect(12f, 12f, 38f, 40f)
                    canvas.stroke()
                    canvas.drawImage(LosslessFactory.createFromImage(input, image), 30f, 300f, 350f, 150f)
                    canvas.beginText()
                    canvas.setFont(PDType1Font.HELVETICA, 20f)
                    canvas.newLineAtOffset(30f, 550f)
                    canvas.showText("Good morning")
                    canvas.endText()
                }
                input.save(bytes)
            } finally {
                image.recycle()
            }
        }
        val destination = File.createTempFile("translation-test", ".pdf", context.cacheDir)
        val original = LocalDocumentSource("mixed.pdf", bytes = bytes.toByteArray())
        val output = LocalDocumentSource("translated.pdf", path = destination.absolutePath)
        try {
            exportTranslatedPdf(context, original, null, destination, raster = false) { bitmap, layer ->
                check(bitmap != null && layer.hasRaster)
                val imageBounds = layer.rasterAreas.single()
                assertTrue(imageBounds.toString(), imageBounds.contains(.25f, .5f) && !imageBounds.contains(.1f, .1f))
                val native = layer.nativeTranslationRegions()
                val raster = ImageTextRegion(TranslationBlock("image", "HELLO"), NormalizedRect(.12f, .48f, .36f, .54f))
                PdfPageTranslation(native, listOf(raster), mapOf(native.single().block.id to "Доброе утро", "image" to "Привет"))
            }
            val extracted = PdfTextExtractor.extractPageTextLayer(context, output, 0).plainText
            assertTrue(extracted, extracted.contains("Доброе утро") && extracted.contains("Привет"))
            PDDocument.load(destination).use { result ->
                val page = result.getPage(0)
                assertEquals(2, page.resources.xObjectNames.count())
                assertEquals(1, page.annotations.size)
                val parser = com.tom_roush.pdfbox.pdfparser.PDFStreamParser(page)
                parser.parse()
                assertTrue(parser.tokens.filterIsInstance<com.tom_roush.pdfbox.contentstream.operator.Operator>().any { it.name == "re" })
            }
            assertEquals("Good morning", PdfTextExtractor.extractPageTextLayer(context, original, 0).plainText)
        } finally {
            destination.delete()
        }
    }

    @Test
    fun rotatedRasterPdfKeepsDisplayedOrientationAndSearchLayer() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        PDFBoxResourceLoader.init(context)
        val bytes = ByteArrayOutputStream()
        PDDocument().use { input ->
            val page = PDPage(com.tom_roush.pdfbox.pdmodel.common.PDRectangle(200f, 300f)).apply { rotation = 90 }
            input.addPage(page)
            PDPageContentStream(input, page).use { canvas ->
                canvas.setNonStrokingColor(210, 55, 40)
                canvas.addRect(0f, 0f, 80f, 100f)
                canvas.fill()
            }
            input.save(bytes)
        }
        val destination = File.createTempFile("rotation-test", ".pdf", context.cacheDir)
        val original = LocalDocumentSource("rotated.pdf", bytes = bytes.toByteArray())
        val output = LocalDocumentSource("translated.pdf", path = destination.absolutePath)
        try {
            exportTranslatedPdf(context, original, null, destination, raster = true) { _, layer ->
                assertEquals(90, layer.rotation)
                val region = ImageTextRegion(TranslationBlock("image", "test"), NormalizedRect(.45f, .4f, .85f, .5f))
                PdfPageTranslation(emptyList(), listOf(region), mapOf("image" to "Проверка"))
            }
            assertEquals("Проверка", PdfTextExtractor.extractPageTextLayer(context, output, 0).plainText)
            openPdfViewer(context, original).use { before ->
                openPdfViewer(context, output).use { after ->
                    val source = before.renderPage(0, 400)
                    val exported = after.renderPage(0, 400)
                    assertEquals(source.width, exported.width)
                    assertEquals(source.height, exported.height)
                    for ((x, y) in listOf(.1f to .1f, .1f to .9f, .9f to .1f, .9f to .9f)) {
                        val a = source.getPixel((x * source.width).toInt(), (y * source.height).toInt())
                        val b = exported.getPixel((x * exported.width).toInt(), (y * exported.height).toInt())
                        assertTrue(kotlin.math.abs(Color.green(a) - Color.green(b)) < 18)
                    }
                }
            }
        } finally {
            destination.delete()
        }
    }

    @Test
    fun webRedrawKeepsOriginalPixelDimensionsAndComicSubtitleLeavesSourceVisible() = runBlocking {
        val image = Bitmap.createBitmap(2400, 1600, Bitmap.Config.ARGB_8888)
        try {
            image.eraseColor(Color.WHITE)
            val bounds = NormalizedRect(.2f, .2f, .45f, .31f)
            Canvas(image).drawRect(550f, 350f, 750f, 420f, Paint().apply { color = Color.BLACK })
            val stored = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            val proxy = checkNotNull(decodeOcrBitmap(stored, 1000))
            try { assertTrue(proxy.width < image.width) } finally { proxy.recycle() }
            val source = checkNotNull(decodeOriginalTranslationBitmap(stored))
            try {
                val effects = listOf(ImageTextRegion(TranslationBlock("sfx", "БАМ", kind = "sfx"), bounds))
                assertTrue(effects.withSoundEffects(ComicSoundEffects.KEEP_ORIGINAL).isEmpty())
                val subtitle = effects.withSoundEffects(ComicSoundEffects.SUBTITLE).single()
                assertTrue(subtitle.placedBounds().top > bounds.bottom)
                val translated = composeTranslationImage(source, listOf(subtitle), mapOf("sfx" to "BOOM"))
                try {
                    assertEquals(Color.BLACK, translated.getPixel(590, 370))
                    val url = checkNotNull(encodeWebTranslationBitmap(translated))
                    val data = android.util.Base64.decode(url.substringAfter(','), android.util.Base64.DEFAULT)
                    val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(data, 0, data.size, size)
                    assertEquals(2400, size.outWidth)
                    assertEquals(1600, size.outHeight)
                } finally { translated.recycle() }
            } finally { source.recycle() }
        } finally { image.recycle() }
    }

    @Test
    fun paddleRecognizesPixelsWhenModelsAreSeeded() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val path = InstrumentationRegistry.getArguments().getString("paddleDirectory")
        org.junit.Assume.assumeNotNull(path)
        val root = File(checkNotNull(path))
        val model = InstrumentationRegistry.getArguments().getString("paddleRecognizer", "paddle-v6-rec")
        val sample = when (model) {
            "paddle-v5-ko" -> "안녕하세요 여러분"
            "paddle-v5-cyrillic" -> "ПРИВЕТ МИР"
            else -> "HELLO WORLD"
        }
        val bitmap = Bitmap.createBitmap(640, 240, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            canvas.drawText(sample, 30f, 140f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 72f
            })
            val ocr = OcrEngineManager(instrumentation.targetContext)
            val detected = ocr.recognizeTranslationPaddle(bitmap, File(root, "paddle-v6-det/test"), File(root, "$model/test"))
                .getOrThrow()
            assertTrue(detected.fullText, detected.fullText.replace(" ", "").contains(sample.substringBefore(' '), ignoreCase = true))
        } finally {
            bitmap.recycle()
        }
    }
}
