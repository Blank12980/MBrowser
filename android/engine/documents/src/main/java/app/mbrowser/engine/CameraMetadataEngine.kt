package app.mbrowser.engine

import app.mbrowser.data.CameraLocationMode
import app.mbrowser.data.CameraPrivacyConfig
import app.mbrowser.engine.documents.R
import java.io.File
import java.util.Locale

data class CameraLocationPreset(
    val id: String,
    val name: String,
    val country: String,
    val latitude: Double,
    val longitude: Double,
)

data class EffectiveCameraLocation(
    val latitude: Double,
    val longitude: Double,
    val label: String,
)

/**
 * Управление метаданными фото (JPEG EXIF) и видео (MP4 ISO-BMFF `©xyz`):
 * удаление сведений об устройстве и запись выбранного местоположения или полного отсутствия геоданных.
 */
object CameraMetadataEngine {

    val CAMERA_LOCATION_PRESETS: List<CameraLocationPreset>
        get() = listOf(
            CameraLocationPreset(
                "amsterdam",
                docStr(R.string.doc_city_amsterdam, "Amsterdam"),
                docStr(R.string.doc_country_nl, "Netherlands"),
                52.3676,
                4.9041,
            ),
            CameraLocationPreset(
                "london",
                docStr(R.string.doc_city_london, "London"),
                docStr(R.string.doc_country_uk, "United Kingdom"),
                51.5074,
                -0.1278,
            ),
            CameraLocationPreset(
                "berlin",
                docStr(R.string.doc_city_berlin, "Berlin"),
                docStr(R.string.doc_country_de, "Germany"),
                52.5200,
                13.4050,
            ),
            CameraLocationPreset(
                "paris",
                docStr(R.string.doc_city_paris, "Paris"),
                docStr(R.string.doc_country_fr, "France"),
                48.8566,
                2.3522,
            ),
            CameraLocationPreset(
                "zurich",
                docStr(R.string.doc_city_zurich, "Zurich"),
                docStr(R.string.doc_country_ch, "Switzerland"),
                47.3769,
                8.5417,
            ),
            CameraLocationPreset(
                "reykjavik",
                docStr(R.string.doc_city_reykjavik, "Reykjavik"),
                docStr(R.string.doc_country_is, "Iceland"),
                64.1466,
                -21.9426,
            ),
            CameraLocationPreset(
                "tokyo",
                docStr(R.string.doc_city_tokyo, "Tokyo"),
                docStr(R.string.doc_country_jp, "Japan"),
                35.6762,
                139.6503,
            ),
            CameraLocationPreset(
                "singapore",
                docStr(R.string.doc_city_singapore, "Singapore"),
                docStr(R.string.doc_country_sg, "Singapore"),
                1.3521,
                103.8198,
            ),
            CameraLocationPreset(
                "new_york",
                docStr(R.string.doc_city_new_york, "New York"),
                docStr(R.string.doc_country_us, "USA"),
                40.7128,
                -74.0060,
            ),
            CameraLocationPreset(
                "san_francisco",
                docStr(R.string.doc_city_san_francisco, "San Francisco"),
                docStr(R.string.doc_country_us, "USA"),
                37.7749,
                -122.4194,
            ),
            CameraLocationPreset(
                "toronto",
                docStr(R.string.doc_city_toronto, "Toronto"),
                docStr(R.string.doc_country_ca, "Canada"),
                43.6532,
                -79.3832,
            ),
            CameraLocationPreset(
                "sydney",
                docStr(R.string.doc_city_sydney, "Sydney"),
                docStr(R.string.doc_country_au, "Australia"),
                -33.8688,
                151.2093,
            ),
            CameraLocationPreset(
                "dubai",
                docStr(R.string.doc_city_dubai, "Dubai"),
                docStr(R.string.doc_country_ae, "UAE"),
                25.2048,
                55.2708,
            ),
            CameraLocationPreset(
                "istanbul",
                docStr(R.string.doc_city_istanbul, "Istanbul"),
                docStr(R.string.doc_country_tr, "Turkey"),
                41.0082,
                28.9784,
            ),
            CameraLocationPreset(
                "moscow",
                docStr(R.string.doc_city_moscow, "Moscow"),
                docStr(R.string.doc_country_ru, "Russia"),
                55.7558,
                37.6173,
            ),
            CameraLocationPreset(
                "null_island",
                docStr(R.string.doc_city_null_island, "Null Island"),
                docStr(R.string.doc_country_atlantic, "Atlantic"),
                0.0,
                0.0,
            ),
        )

    fun findPreset(id: String): CameraLocationPreset =
        CAMERA_LOCATION_PRESETS.firstOrNull { it.id == id } ?: CAMERA_LOCATION_PRESETS.first()

    fun isValidCoordinates(lat: Double, lon: Double): Boolean =
        lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0

    fun parseCoordinate(raw: String, min: Double, max: Double): Double? {
        val cleaned = raw.trim().replace(',', '.')
        if (cleaned.isEmpty()) return null
        val value = cleaned.toDoubleOrNull() ?: return null
        if (!value.isFinite() || value < min || value > max) return null
        return value
    }

    fun formatCoordinates(lat: Double, lon: Double): String =
        String.format(Locale.US, "%.4f, %.4f", lat, lon)

    fun formatIso6709Location(lat: Double, lon: Double): String =
        String.format(Locale.US, "%+08.4f%+09.4f/", lat, lon)

    fun resolveEffectiveLocation(config: CameraPrivacyConfig): EffectiveCameraLocation? =
        when (config.locationMode) {
            CameraLocationMode.NONE -> null
            CameraLocationMode.PRESET -> {
                val preset = findPreset(config.presetId)
                EffectiveCameraLocation(
                    latitude = preset.latitude,
                    longitude = preset.longitude,
                    label = preset.name,
                )
            }
            CameraLocationMode.CUSTOM -> {
                if (!isValidCoordinates(config.customLatitude, config.customLongitude)) {
                    null
                } else {
                    val label = config.customPlaceLabel.trim().ifBlank {
                        formatCoordinates(config.customLatitude, config.customLongitude)
                    }
                    EffectiveCameraLocation(
                        latitude = config.customLatitude,
                        longitude = config.customLongitude,
                        label = label,
                    )
                }
            }
        }

    fun summarizeCameraPrivacy(config: CameraPrivacyConfig): String =
        when (config.locationMode) {
            CameraLocationMode.NONE -> docStr(R.string.doc_cam_no_geodata, "No geodata")
            CameraLocationMode.PRESET -> findPreset(config.presetId).name
            CameraLocationMode.CUSTOM -> resolveEffectiveLocation(config)?.label
                ?: docStr(R.string.doc_cam_no_geodata, "No geodata")
        }

    fun describeMetadataEffect(config: CameraPrivacyConfig): String {
        val loc = resolveEffectiveLocation(config)
        val locationText = if (loc == null) {
            docStr(
                R.string.doc_cam_meta_no_geo,
                "Location is not written to video or photo metadata.",
            )
        } else {
            docStr(
                R.string.doc_cam_meta_geo_place,
                "Metadata will record location: %1\$s (%2\$s).",
                loc.label,
                formatCoordinates(loc.latitude, loc.longitude),
            )
        }
        val deviceText = if (config.stripDeviceMetadata) {
            docStr(
                R.string.doc_cam_meta_strip_dev,
                "Device model, manufacturer, and service tags are removed.",
            )
        } else {
            docStr(
                R.string.doc_cam_meta_keep_dev,
                "Technical camera tags are kept; only geolocation changes.",
            )
        }
        return "$locationText $deviceText"
    }

    fun buildCxyzBox(iso6709: String): ByteArray = Mp4MetadataCodec.buildCxyzBox(iso6709)

    fun buildUdtaLocationBox(iso6709: String): ByteArray = Mp4MetadataCodec.buildUdtaLocationBox(iso6709)

    fun sanitizeMp4Bytes(input: ByteArray, config: CameraPrivacyConfig): ByteArray =
        Mp4MetadataCodec.sanitizeMp4Bytes(input, config)

    fun sanitizeMp4BytesOrNull(input: ByteArray, config: CameraPrivacyConfig): ByteArray? =
        Mp4MetadataCodec.sanitizeMp4BytesOrNull(input, config)

    /**
     * Потоковая обработка MP4-файла: `mdat` копируется блоками по 64 КБ без загрузки видео в память.
     */
    fun applyVideoMetadata(file: File, config: CameraPrivacyConfig): Boolean =
        Mp4MetadataCodec.applyVideoMetadata(file, config)

    fun extractMp4Location(input: ByteArray): String? =
        Mp4MetadataCodec.extractMp4Location(input)

    fun extractMp4Location(file: File): String? =
        Mp4MetadataCodec.extractMp4Location(file)

    fun sanitizeJpegBytes(jpegBytes: ByteArray, config: CameraPrivacyConfig): ByteArray =
        JpegExifMetadataCodec.sanitizeJpegBytes(jpegBytes, config)

    fun sanitizeJpegBytesOrNull(jpegBytes: ByteArray, config: CameraPrivacyConfig): ByteArray? =
        JpegExifMetadataCodec.sanitizeJpegBytesOrNull(jpegBytes, config)

    fun applyPhotoMetadataToFile(file: File, config: CameraPrivacyConfig): Boolean =
        JpegExifMetadataCodec.applyPhotoMetadataToFile(file, config)

    fun extractJpegOrientation(jpegBytes: ByteArray): Int =
        JpegExifMetadataCodec.extractJpegOrientation(jpegBytes)

    fun extractJpegGpsLocation(jpegBytes: ByteArray): Pair<Double, Double>? =
        JpegExifMetadataCodec.extractJpegGpsLocation(jpegBytes)
}
