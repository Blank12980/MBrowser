package app.mbrowser.ui.theme

import androidx.annotation.StringRes
import app.mbrowser.core.designsystem.R
import app.mbrowser.data.AiModelRole
import app.mbrowser.data.AiRoutingFeature
import app.mbrowser.data.CameraLocationMode
import app.mbrowser.data.ChromeRevealMode
import app.mbrowser.data.ChromeScrollSensitivity
import app.mbrowser.data.HomeBackgroundType
import app.mbrowser.data.LocalLlmCapability
import app.mbrowser.data.ProxyProtocol
import app.mbrowser.data.ReaderTheme
import app.mbrowser.data.StorageCategoryId
import app.mbrowser.data.ThemePreference

@StringRes
fun AiModelRole.labelRes(): Int = when (this) {
    AiModelRole.LLM -> R.string.ai_role_llm
    AiModelRole.IMAGE_GENERATE -> R.string.ai_role_image_generate
    AiModelRole.DECISION -> R.string.ai_role_decision
    AiModelRole.ASR -> R.string.ai_role_asr
    AiModelRole.TTS -> R.string.ai_role_tts
}

@StringRes
fun ThemePreference.labelRes(): Int = when (this) {
    ThemePreference.SYSTEM -> R.string.theme_system
    ThemePreference.LIGHT -> R.string.theme_light
    ThemePreference.LIGHT_HIGH_CONTRAST -> R.string.theme_light_hc
    ThemePreference.DARK -> R.string.theme_dark
    ThemePreference.DARK_HIGH_CONTRAST -> R.string.theme_dark_hc
}

@StringRes
fun ReaderTheme.labelRes(): Int = when (this) {
    ReaderTheme.PAPER -> R.string.reader_theme_paper
    ReaderTheme.SEPIA -> R.string.reader_theme_sepia
    ReaderTheme.SLATE -> R.string.reader_theme_slate
    ReaderTheme.INK -> R.string.reader_theme_ink
}

@StringRes
fun ProxyProtocol.labelRes(): Int = when (this) {
    ProxyProtocol.DIRECT -> R.string.proxy_proto_direct
    ProxyProtocol.SOCKS5 -> R.string.proxy_proto_socks5
    ProxyProtocol.HTTP -> R.string.proxy_proto_http
}

@StringRes
fun HomeBackgroundType.labelRes(): Int = when (this) {
    HomeBackgroundType.THEME_SURFACE -> R.string.home_bg_theme
    HomeBackgroundType.CUSTOM_COLOR -> R.string.home_bg_color
    HomeBackgroundType.IMAGE_FILE -> R.string.home_bg_image
}

@StringRes
fun AiRoutingFeature.titleRes(): Int = when (this) {
    AiRoutingFeature.TEXT_TRANSLATION -> R.string.routing_text_translation_title
    AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION -> R.string.routing_image_overlay_title
    AiRoutingFeature.IMAGE_GENERATION -> R.string.routing_image_gen_title
    AiRoutingFeature.AGENT -> R.string.routing_agent_title
    AiRoutingFeature.DECISION_GATE -> R.string.routing_decision_title
    AiRoutingFeature.ASR -> R.string.routing_asr_title
    AiRoutingFeature.TTS -> R.string.routing_tts_title
}

@StringRes
fun AiRoutingFeature.descriptionRes(): Int = when (this) {
    AiRoutingFeature.TEXT_TRANSLATION -> R.string.routing_text_translation_desc
    AiRoutingFeature.IMAGE_OVERLAY_TRANSLATION -> R.string.routing_image_overlay_desc
    AiRoutingFeature.IMAGE_GENERATION -> R.string.routing_image_gen_desc
    AiRoutingFeature.AGENT -> R.string.routing_agent_desc
    AiRoutingFeature.DECISION_GATE -> R.string.routing_decision_desc
    AiRoutingFeature.ASR -> R.string.routing_asr_desc
    AiRoutingFeature.TTS -> R.string.routing_tts_desc
}

@StringRes
fun CameraLocationMode.labelRes(): Int = when (this) {
    CameraLocationMode.NONE -> R.string.camera_loc_none
    CameraLocationMode.PRESET -> R.string.camera_loc_preset
    CameraLocationMode.CUSTOM -> R.string.camera_loc_custom
}

@StringRes
fun ChromeRevealMode.labelRes(): Int = when (this) {
    ChromeRevealMode.SCROLL_OR_DOUBLE_TAP -> R.string.chrome_reveal_scroll_label
    ChromeRevealMode.DOUBLE_TAP_ONLY -> R.string.chrome_reveal_double_label
    ChromeRevealMode.TRIPLE_TAP_ONLY -> R.string.chrome_reveal_triple_label
    ChromeRevealMode.MANUAL_ONLY -> R.string.chrome_reveal_manual_label
}

@StringRes
fun ChromeRevealMode.shortLabelRes(): Int = when (this) {
    ChromeRevealMode.SCROLL_OR_DOUBLE_TAP -> R.string.chrome_reveal_scroll_short
    ChromeRevealMode.DOUBLE_TAP_ONLY -> R.string.chrome_reveal_double_short
    ChromeRevealMode.TRIPLE_TAP_ONLY -> R.string.chrome_reveal_triple_short
    ChromeRevealMode.MANUAL_ONLY -> R.string.chrome_reveal_manual_short
}

@StringRes
fun ChromeRevealMode.subtitleRes(): Int = when (this) {
    ChromeRevealMode.SCROLL_OR_DOUBLE_TAP -> R.string.chrome_reveal_scroll_sub
    ChromeRevealMode.DOUBLE_TAP_ONLY -> R.string.chrome_reveal_double_sub
    ChromeRevealMode.TRIPLE_TAP_ONLY -> R.string.chrome_reveal_triple_sub
    ChromeRevealMode.MANUAL_ONLY -> R.string.chrome_reveal_manual_sub
}

@StringRes
fun ChromeScrollSensitivity.labelRes(): Int = when (this) {
    ChromeScrollSensitivity.LOW -> R.string.chrome_scroll_low
    ChromeScrollSensitivity.MEDIUM -> R.string.chrome_scroll_medium
    ChromeScrollSensitivity.HIGH -> R.string.chrome_scroll_high
}

@StringRes
fun StorageCategoryId.labelRes(): Int = when (this) {
    StorageCategoryId.PROFILE_DATA -> R.string.storage_cat_profile_label
    StorageCategoryId.TAB_SESSIONS -> R.string.storage_cat_sessions_label
    StorageCategoryId.SITE_CACHE -> R.string.storage_cat_site_cache_label
    StorageCategoryId.ENGINE_DATA -> R.string.storage_cat_engine_label
    StorageCategoryId.OFFLINE_PAGES -> R.string.storage_cat_offline_label
    StorageCategoryId.DOWNLOADS -> R.string.storage_cat_downloads_label
    StorageCategoryId.MODELS -> R.string.storage_cat_models_label
    StorageCategoryId.ASSISTANT_FILES -> R.string.storage_cat_assistant_label
    StorageCategoryId.TEMP_FILES -> R.string.storage_cat_temp_label
    StorageCategoryId.OTHER -> R.string.storage_cat_other_label
}

@StringRes
fun StorageCategoryId.detailRes(): Int = when (this) {
    StorageCategoryId.PROFILE_DATA -> R.string.storage_cat_profile_detail
    StorageCategoryId.TAB_SESSIONS -> R.string.storage_cat_sessions_detail
    StorageCategoryId.SITE_CACHE -> R.string.storage_cat_site_cache_detail
    StorageCategoryId.ENGINE_DATA -> R.string.storage_cat_engine_detail
    StorageCategoryId.OFFLINE_PAGES -> R.string.storage_cat_offline_detail
    StorageCategoryId.DOWNLOADS -> R.string.storage_cat_downloads_detail
    StorageCategoryId.MODELS -> R.string.storage_cat_models_detail
    StorageCategoryId.ASSISTANT_FILES -> R.string.storage_cat_assistant_detail
    StorageCategoryId.TEMP_FILES -> R.string.storage_cat_temp_detail
    StorageCategoryId.OTHER -> R.string.storage_cat_other_detail
}

@StringRes
fun LocalLlmCapability.labelRes(): Int = when (this) {
    LocalLlmCapability.AGENT -> R.string.local_llm_cap_agent
    LocalLlmCapability.CHAT -> R.string.local_llm_cap_chat
    LocalLlmCapability.TRANSLATE -> R.string.local_llm_cap_translate
}
