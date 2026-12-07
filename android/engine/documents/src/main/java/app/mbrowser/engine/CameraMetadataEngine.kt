package app.mbrowser.engine

import app.mbrowser.data.CameraLocationMode
import app.mbrowser.data.CameraPrivacyConfig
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

    val CAMERA_LOCATION_PRESETS: List<CameraLocationPreset> = listOf(
        CameraLocationPreset("amsterdam", "Амстердам", "Нидерланды", 52.3676, 4.9041),
        CameraLocationPreset("london", "Лондон", "Великобритания", 51.5074, -0.1278),
        CameraLocationPreset("berlin", "Берлин", "Германия", 52.5200, 13.4050),
        CameraLocationPreset("paris", "Париж", "Франция", 48.8566, 2.3522),
        CameraLocationPreset("zurich", "Цюрих", "Швейцария", 47.3769, 8.5417),
        CameraLocationPreset("reykjavik", "Рейкьявик", "Исландия", 64.1466, -21.9426),
        CameraLocationPreset("tokyo", "Токио", "Япония", 35.6762, 139.6503),
        CameraLocationPreset("singapore", "Сингапур", "Сингапур", 1.3521, 103.8198),
        CameraLocationPreset("new_york", "Нью-Йорк", "США", 40.7128, -74.0060),
        CameraLocationPreset("san_francisco", "Сан-Франциско", "США", 37.7749, -122.4194),
        CameraLocationPreset("toronto", "Торонто", "Канада", 43.6532, -79.3832),
        CameraLocationPreset("sydney", "Сидней", "Австралия", -33.8688, 151.2093),
        CameraLocationPreset("dubai", "Дубай", "ОАЭ", 25.2048, 55.2708),
        CameraLocationPreset("istanbul", "Стамбул", "Турция", 41.0082, 28.9784),
        CameraLocationPreset("moscow", "Москва", "Россия", 55.7558, 37.6173),
        CameraLocationPreset("null_island", "Нулевой остров", "Атлантика", 0.0, 0.0),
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
            CameraLocationMode.NONE -> "Без геоданных"
            CameraLocationMode.PRESET -> findPreset(config.presetId).name
            CameraLocationMode.CUSTOM -> resolveEffectiveLocation(config)?.label ?: "Без геоданных"
        }

    fun describeMetadataEffect(config: CameraPrivacyConfig): String {
        val loc = resolveEffectiveLocation(config)
        val locationText = if (loc == null) {
            "Геолокация в метаданные видео и фото не записывается."
        } else {
            "В метаданные запишется место: ${loc.label} (${formatCoordinates(loc.latitude, loc.longitude)})."
        }
        val deviceText = if (config.stripDeviceMetadata) {
            "Модель, производитель и служебные теги устройства удаляются."
        } else {
            "Технические теги камеры сохраняются, меняется только геолокация."
        }
        return "$locationText $deviceText"
    }

    fun buildCxyzBox(iso6709: String): ByteArray = Mp4MetadataCodec.buildCxyzBox(iso6709)

    fun buildUdtaLocationBox(iso6709: String): ByteArray = Mp4MetadataCodec.buildUdtaLocationBox(iso6709)

    fun sanitizeMp4Bytes(input: ByteArray, config: CameraPrivacyConfig): ByteArray =
        Mp4MetadataCodec.sanitizeMp4Bytes(input, config)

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

    fun applyPhotoMetadataToFile(file: File, config: CameraPrivacyConfig): Boolean =
        JpegExifMetadataCodec.applyPhotoMetadataToFile(file, config)

    fun extractJpegOrientation(jpegBytes: ByteArray): Int =
        JpegExifMetadataCodec.extractJpegOrientation(jpegBytes)

    fun extractJpegGpsLocation(jpegBytes: ByteArray): Pair<Double, Double>? =
        JpegExifMetadataCodec.extractJpegGpsLocation(jpegBytes)
}
