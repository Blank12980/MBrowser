package app.mbrowser.engine

import app.mbrowser.data.CameraLocationMode
import app.mbrowser.data.CameraPrivacyConfig
import app.mbrowser.data.PersistedProfileState
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import kotlin.math.abs

class CameraMetadataEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun presetLookupAndLocationResolutionWorkAcrossModes() {
        val fallback = CameraMetadataEngine.findPreset("unknown-city")
        assertEquals("amsterdam", fallback.id)

        val none = CameraPrivacyConfig(locationMode = CameraLocationMode.NONE)
        assertNull(CameraMetadataEngine.resolveEffectiveLocation(none))
        assertEquals("No geodata", CameraMetadataEngine.summarizeCameraPrivacy(none))

        val preset = CameraPrivacyConfig(locationMode = CameraLocationMode.PRESET, presetId = "tokyo")
        val resolvedPreset = CameraMetadataEngine.resolveEffectiveLocation(preset)
        assertNotNull(resolvedPreset)
        assertEquals("Tokyo", resolvedPreset!!.label)
        assertEquals(35.6762, resolvedPreset.latitude, 0.0001)
        assertEquals(139.6503, resolvedPreset.longitude, 0.0001)

        val custom = CameraPrivacyConfig(
            locationMode = CameraLocationMode.CUSTOM,
            customLatitude = -33.8688,
            customLongitude = 151.2093,
            customPlaceLabel = "Сидней",
        )
        val resolvedCustom = CameraMetadataEngine.resolveEffectiveLocation(custom)
        assertNotNull(resolvedCustom)
        assertEquals("Сидней", resolvedCustom!!.label)

        val invalidCustom = CameraPrivacyConfig(
            locationMode = CameraLocationMode.CUSTOM,
            customLatitude = Double.NaN,
            customLongitude = 200.0,
        )
        assertNull(CameraMetadataEngine.resolveEffectiveLocation(invalidCustom))
    }

    @Test
    fun coordinateParsingAndIso6709FormattingHandleAllHemispheres() {
        assertEquals(52.3676, CameraMetadataEngine.parseCoordinate(" 52,3676 ", -90.0, 90.0)!!, 0.00001)
        assertEquals(-122.4194, CameraMetadataEngine.parseCoordinate("-122.4194", -180.0, 180.0)!!, 0.00001)
        assertNull(CameraMetadataEngine.parseCoordinate("91.0", -90.0, 90.0))
        assertNull(CameraMetadataEngine.parseCoordinate("-180.1", -180.0, 180.0))
        assertNull(CameraMetadataEngine.parseCoordinate("abc", -90.0, 90.0))

        assertEquals("+52.3676+004.9041/", CameraMetadataEngine.formatIso6709Location(52.3676, 4.9041))
        assertEquals("+40.7128-074.0060/", CameraMetadataEngine.formatIso6709Location(40.7128, -74.0060))
        assertEquals("-33.8688+151.2093/", CameraMetadataEngine.formatIso6709Location(-33.8688, 151.2093))
        assertEquals("-22.9068-043.1729/", CameraMetadataEngine.formatIso6709Location(-22.9068, -43.1729))
        assertEquals("+00.0000+000.0000/", CameraMetadataEngine.formatIso6709Location(0.0, 0.0))
    }

    private fun box(type: String, payload: ByteArray): ByteArray {
        val total = 8 + payload.size
        val out = ByteArray(total)
        out[0] = ((total ushr 24) and 0xFF).toByte()
        out[1] = ((total ushr 16) and 0xFF).toByte()
        out[2] = ((total ushr 8) and 0xFF).toByte()
        out[3] = (total and 0xFF).toByte()
        for (i in 0 until 4) out[4 + i] = type[i].code.toByte()
        System.arraycopy(payload, 0, out, 8, payload.size)
        return out
    }

    private fun int32Be(v: Int): ByteArray = byteArrayOf(
        ((v ushr 24) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        (v and 0xFF).toByte(),
    )

    private fun int64Be(v: Long): ByteArray = ByteArray(8) { i ->
        ((v ushr (56 - i * 8)) and 0xFF).toByte()
    }

    private fun buildSyntheticMp4(moovBeforeMdat: Boolean): Pair<ByteArray, ByteArray> {
        val ftyp = box("ftyp", "isom\u0000\u0000\u0002\u0000isommp41".toByteArray(Charsets.ISO_8859_1))
        val mdatPayload = byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x78)
        val mdat = box("mdat", mdatPayload)

        val metaPayload = "Google Pixel 9 Pro Firmware".toByteArray(Charsets.UTF_8)
        val moovMeta = box("meta", metaPayload)
        val oldUdta = CameraMetadataEngine.buildUdtaLocationBox("+55.7558+037.6173/")
        val trakUdta = box("udta", box("name", "AndroidCamera".toByteArray(Charsets.UTF_8)))

        fun buildMoov(chunkOffset: Long): ByteArray {
            val stcoPayload = ByteArrayOutputStream().apply {
                write(ByteArray(4)) // version + flags
                write(int32Be(1)) // entry count
                write(int32Be(chunkOffset.toInt()))
            }.toByteArray()
            val co64Payload = ByteArrayOutputStream().apply {
                write(ByteArray(4))
                write(int32Be(1))
                write(int64Be(chunkOffset))
            }.toByteArray()
            val stbl = box("stbl", box("stco", stcoPayload) + box("co64", co64Payload))
            val minf = box("minf", stbl)
            val mdia = box("mdia", minf)
            val trak = box("trak", mdia + trakUdta)
            val mvhd = box("mvhd", ByteArray(16))
            return box("moov", mvhd + trak + moovMeta + oldUdta)
        }

        val full = if (moovBeforeMdat) {
            val placeholderMoov = buildMoov(0L)
            val mdatStart = ftyp.size.toLong() + placeholderMoov.size.toLong() + 8L // first byte of mdat payload
            val realMoov = buildMoov(mdatStart)
            ftyp + realMoov + mdat
        } else {
            val mdatStart = ftyp.size.toLong() + 8L
            val realMoov = buildMoov(mdatStart)
            ftyp + mdat + realMoov
        }
        return full to mdatPayload
    }

    private fun readFirstStcoAndCo64(mp4: ByteArray): Pair<Long, Long> {
        fun findBox(data: ByteArray, start: Int, end: Int, target: String): IntRange? {
            var pos = start
            while (pos + 8 <= end) {
                val size = ((data[pos].toInt() and 0xFF) shl 24) or
                    ((data[pos + 1].toInt() and 0xFF) shl 16) or
                    ((data[pos + 2].toInt() and 0xFF) shl 8) or
                    (data[pos + 3].toInt() and 0xFF)
                val type = String(data, pos + 4, 4, Charsets.ISO_8859_1)
                if (type == target) return (pos + 8) until (pos + size)
                pos += size
            }
            return null
        }

        val moov = findBox(mp4, 0, mp4.size, "moov")!!
        val trak = findBox(mp4, moov.first, moov.last + 1, "trak")!!
        val mdia = findBox(mp4, trak.first, trak.last + 1, "mdia")!!
        val minf = findBox(mp4, mdia.first, mdia.last + 1, "minf")!!
        val stbl = findBox(mp4, minf.first, minf.last + 1, "stbl")!!
        val stco = findBox(mp4, stbl.first, stbl.last + 1, "stco")!!
        val co64 = findBox(mp4, stbl.first, stbl.last + 1, "co64")!!

        val stcoVal = ((mp4[stco.first + 8].toLong() and 0xFF) shl 24) or
            ((mp4[stco.first + 9].toLong() and 0xFF) shl 16) or
            ((mp4[stco.first + 10].toLong() and 0xFF) shl 8) or
            (mp4[stco.first + 11].toLong() and 0xFF)

        var co64Val = 0L
        for (i in 0 until 8) {
            co64Val = (co64Val shl 8) or (mp4[co64.first + 8 + i].toLong() and 0xFF)
        }
        return stcoVal to co64Val
    }

    @Test
    fun mp4SanitizerStripsDeviceMetadataAndWritesOrClearsLocationWhileKeepingChunkOffsetsValid() {
        for (moovBeforeMdat in listOf(false, true)) {
            val (mp4, mdatPayload) = buildSyntheticMp4(moovBeforeMdat)

            // 1) Anonymous mode: no location, strip device metadata
            val anonOut = CameraMetadataEngine.sanitizeMp4Bytes(
                mp4,
                CameraPrivacyConfig(locationMode = CameraLocationMode.NONE, stripDeviceMetadata = true),
            )
            assertNull(CameraMetadataEngine.extractMp4Location(anonOut))
            val anonStr = String(anonOut, Charsets.UTF_8)
            assertFalse(anonStr.contains("Google Pixel 9"))
            assertFalse(anonStr.contains("AndroidCamera"))

            val (anonStco, anonCo64) = readFirstStcoAndCo64(anonOut)
            assertEquals(anonStco, anonCo64)
            assertArrayEquals(
                mdatPayload,
                anonOut.copyOfRange(anonStco.toInt(), anonStco.toInt() + mdatPayload.size),
            )

            // 2) Preset city mode: Amsterdam
            val amsOut = CameraMetadataEngine.sanitizeMp4Bytes(
                mp4,
                CameraPrivacyConfig(
                    locationMode = CameraLocationMode.PRESET,
                    presetId = "amsterdam",
                    stripDeviceMetadata = true,
                ),
            )
            assertEquals("+52.3676+004.9041/", CameraMetadataEngine.extractMp4Location(amsOut))
            assertFalse(String(amsOut, Charsets.UTF_8).contains("Google Pixel 9"))

            val (amsStco, amsCo64) = readFirstStcoAndCo64(amsOut)
            assertEquals(amsStco, amsCo64)
            assertArrayEquals(
                mdatPayload,
                amsOut.copyOfRange(amsStco.toInt(), amsStco.toInt() + mdatPayload.size),
            )

            // 3) Streaming file-based applyVideoMetadata
            val file = tempFolder.newFile("video_$moovBeforeMdat.mp4")
            file.writeBytes(mp4)
            val ok = CameraMetadataEngine.applyVideoMetadata(
                file,
                CameraPrivacyConfig(
                    locationMode = CameraLocationMode.CUSTOM,
                    customLatitude = -33.8688,
                    customLongitude = 151.2093,
                    stripDeviceMetadata = true,
                ),
            )
            assertTrue(ok)
            assertEquals("-33.8688+151.2093/", CameraMetadataEngine.extractMp4Location(file))
            val diskBytes = file.readBytes()
            val (diskStco, diskCo64) = readFirstStcoAndCo64(diskBytes)
            assertEquals(diskStco, diskCo64)
            assertArrayEquals(
                mdatPayload,
                diskBytes.copyOfRange(diskStco.toInt(), diskStco.toInt() + mdatPayload.size),
            )
        }
    }

    @Test
    fun mp4SanitizerCanPreserveValidDeviceMetaWhenStripDisabledAndDropsUnparseableMeta() {
        val (mp4, _) = buildSyntheticMp4(moovBeforeMdat = true)
        // B282: unparseable raw `meta` box must fail closed and be dropped even when stripDeviceMetadata = false.
        val out = CameraMetadataEngine.sanitizeMp4Bytes(
            mp4,
            CameraPrivacyConfig(
                locationMode = CameraLocationMode.NONE,
                stripDeviceMetadata = false,
            ),
        )
        assertNull(CameraMetadataEngine.extractMp4Location(out))
        assertFalse(String(out, Charsets.UTF_8).contains("Google Pixel 9"))

        // Valid `meta/keys/ilst` with non-location device info is preserved while location keys are stripped.
        val ftyp = box("ftyp", "isom\u0000\u0000\u0002\u0000isommp41".toByteArray(Charsets.ISO_8859_1))
        val key1 = box("mdta", "com.apple.quicktime.make".toByteArray(Charsets.UTF_8))
        val key2 = box("mdta", "com.apple.quicktime.location.ISO6709".toByteArray(Charsets.UTF_8))
        val keysBox = box("keys", ByteArray(4) + int32Be(2) + key1 + key2)
        val makeItem = box("\u0000\u0000\u0000\u0001", box("data", ByteArray(8) + "Google Pixel 9".toByteArray(Charsets.UTF_8)))
        val locItem = box("\u0000\u0000\u0000\u0002", box("data", ByteArray(8) + "+55.7558+037.6173/".toByteArray(Charsets.UTF_8)))
        val metaBox = box("meta", ByteArray(4) + keysBox + box("ilst", makeItem + locItem))
        val moovBox = box("moov", box("mvhd", ByteArray(16)) + metaBox)
        val validMp4 = ftyp + moovBox + box("mdat", byteArrayOf(1, 2, 3, 4))
        val preserved = CameraMetadataEngine.sanitizeMp4Bytes(
            validMp4,
            CameraPrivacyConfig(locationMode = CameraLocationMode.NONE, stripDeviceMetadata = false),
        )
        val preservedText = String(preserved, Charsets.UTF_8)
        assertTrue(preservedText.contains("Google Pixel 9"))
        assertFalse(preservedText.contains("+55.7558+037.6173/"))
    }

    @Test
    fun mp4SanitizerAlwaysStripsQuickTimeMetaKeysLocationWhenStripDisabled() {
        val ftyp = box("ftyp", "isom\u0000\u0000\u0002\u0000isommp41".toByteArray(Charsets.ISO_8859_1))
        val key1 = box("mdta", "com.apple.quicktime.make".toByteArray(Charsets.UTF_8))
        val key2 = box("mdta", "com.apple.quicktime.location.ISO6709".toByteArray(Charsets.UTF_8))
        val keysBox = box("keys", ByteArray(4) + int32Be(2) + key1 + key2)
        val makeItem = box("\u0000\u0000\u0000\u0001", box("data", ByteArray(8) + "Pixel".toByteArray(Charsets.UTF_8)))
        val locItem = box("\u0000\u0000\u0000\u0002", box("data", ByteArray(8) + "+55.7558+037.6173/".toByteArray(Charsets.UTF_8)))
        val ilstBox = box("ilst", makeItem + locItem)
        val metaBox = box("meta", ByteArray(4) + keysBox + ilstBox)
        val moovBox = box("moov", box("mvhd", ByteArray(16)) + metaBox)
        val mdat = box("mdat", byteArrayOf(1, 2, 3, 4))
        val mp4 = ftyp + moovBox + mdat

        val out = CameraMetadataEngine.sanitizeMp4Bytes(
            mp4,
            CameraPrivacyConfig(locationMode = CameraLocationMode.NONE, stripDeviceMetadata = false),
        )
        val outText = String(out, Charsets.UTF_8)
        assertTrue(outText.contains("Pixel"))
        assertEquals(false, outText.contains("+55.7558+037.6173/"))
    }

    private fun buildSyntheticJpeg(littleEndianExif: Boolean, orientation: Int): Pair<ByteArray, ByteArray> {
        val app0 = byteArrayOf(
            0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10,
            'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0x00,
            0x01, 0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
        )

        val tiff = ByteArrayOutputStream()
        fun u16(v: Int) {
            if (littleEndianExif) {
                tiff.write(v and 0xFF); tiff.write((v ushr 8) and 0xFF)
            } else {
                tiff.write((v ushr 8) and 0xFF); tiff.write(v and 0xFF)
            }
        }

        fun u32(v: Int) {
            if (littleEndianExif) {
                tiff.write(v and 0xFF)
                tiff.write((v ushr 8) and 0xFF)
                tiff.write((v ushr 16) and 0xFF)
                tiff.write((v ushr 24) and 0xFF)
            } else {
                tiff.write((v ushr 24) and 0xFF)
                tiff.write((v ushr 16) and 0xFF)
                tiff.write((v ushr 8) and 0xFF)
                tiff.write(v and 0xFF)
            }
        }

        val makeBytes = "GooglePixel9Pro\u0000".toByteArray(Charsets.US_ASCII)
        if (littleEndianExif) {
            tiff.write('I'.code); tiff.write('I'.code)
        } else {
            tiff.write('M'.code); tiff.write('M'.code)
        }
        u16(0x002A)
        u32(8)
        // IFD0: 2 entries (Make, Orientation)
        val ifd0Size = 2 + 2 * 12 + 4
        val makeOffset = 8 + ifd0Size
        u16(2)
        // Make (0x010F), ASCII (2)
        u16(0x010F); u16(2); u32(makeBytes.size); u32(makeOffset)
        // Orientation (0x0112), SHORT (3)
        u16(0x0112); u16(3); u32(1); u16(orientation); u16(0)
        u32(0)
        tiff.write(makeBytes)

        val tiffBytes = tiff.toByteArray()
        val app1Len = 2 + 6 + tiffBytes.size
        val app1 = ByteArrayOutputStream().apply {
            write(0xFF); write(0xE1)
            write((app1Len ushr 8) and 0xFF); write(app1Len and 0xFF)
            write("Exif\u0000\u0000".toByteArray(Charsets.US_ASCII))
            write(tiffBytes)
        }.toByteArray()

        val commentPayload = "SecretCameraComment".toByteArray(Charsets.US_ASCII)
        val comLen = 2 + commentPayload.size
        val com = ByteArrayOutputStream().apply {
            write(0xFF); write(0xFE)
            write((comLen ushr 8) and 0xFF); write(comLen and 0xFF)
            write(commentPayload)
        }.toByteArray()

        val scanPayload = byteArrayOf(
            0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 0x01, 0x01, 0x00, 0x00, 0x3F, 0x00,
            0x12, 0x34, 0x56, 0x78,
            0xFF.toByte(), 0xD9.toByte(),
        )

        val full = ByteArrayOutputStream().apply {
            write(0xFF); write(0xD8)
            write(app0)
            write(app1)
            write(com)
            write(scanPayload)
        }.toByteArray()
        return full to scanPayload
    }

    @Test
    fun jpegSanitizerStripsDeviceExifPreservesOrientationAndWritesCoordinates() {
        for (littleEndian in listOf(true, false)) {
            val (jpeg, scanPayload) = buildSyntheticJpeg(littleEndianExif = littleEndian, orientation = 6)

            // 1) Anonymous mode: no GPS, device tags stripped, Orientation preserved
            val anon = CameraMetadataEngine.sanitizeJpegBytes(
                jpeg,
                CameraPrivacyConfig(locationMode = CameraLocationMode.NONE, stripDeviceMetadata = true),
            )
            assertEquals(6, CameraMetadataEngine.extractJpegOrientation(anon))
            assertNull(CameraMetadataEngine.extractJpegGpsLocation(anon))
            val anonAscii = String(anon, Charsets.ISO_8859_1)
            assertFalse(anonAscii.contains("GooglePixel9Pro"))
            assertFalse(anonAscii.contains("SecretCameraComment"))
            assertArrayEquals(
                scanPayload,
                anon.copyOfRange(anon.size - scanPayload.size, anon.size),
            )

            // 2) Custom coordinates in all 4 hemispheres
            val coords = listOf(
                52.3676 to 4.9041,
                40.7128 to -74.0060,
                -33.8688 to 151.2093,
                -22.9068 to -43.1729,
            )
            for ((lat, lon) in coords) {
                val geo = CameraMetadataEngine.sanitizeJpegBytes(
                    jpeg,
                    CameraPrivacyConfig(
                        locationMode = CameraLocationMode.CUSTOM,
                        customLatitude = lat,
                        customLongitude = lon,
                        stripDeviceMetadata = true,
                    ),
                )
                assertEquals(6, CameraMetadataEngine.extractJpegOrientation(geo))
                val parsed = CameraMetadataEngine.extractJpegGpsLocation(geo)
                assertNotNull(parsed)
                assertTrue(abs(parsed!!.first - lat) < 0.0002)
                assertTrue(abs(parsed.second - lon) < 0.0002)
                assertFalse(String(geo, Charsets.ISO_8859_1).contains("GooglePixel9Pro"))
            }
        }
    }

    @Test
    fun persistedProfileStateRoundTripsCameraPrivacyAndToleratesLegacyJson() {
        val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val state = PersistedProfileState(
            cameraPrivacyConfig = CameraPrivacyConfig(
                locationMode = CameraLocationMode.CUSTOM,
                presetId = "berlin",
                customLatitude = 47.3769,
                customLongitude = 8.5417,
                customPlaceLabel = "Цюрих",
                stripDeviceMetadata = false,
            )
        )
        val encoded = codec.encodeToString(PersistedProfileState.serializer(), state)
        val decoded = codec.decodeFromString(PersistedProfileState.serializer(), encoded)
        assertEquals(state.cameraPrivacyConfig, decoded.cameraPrivacyConfig)

        val legacy = codec.decodeFromString(PersistedProfileState.serializer(), """{"activeTabId":"tab-1"}""")
        assertEquals(CameraPrivacyConfig(), legacy.cameraPrivacyConfig)
    }
}
