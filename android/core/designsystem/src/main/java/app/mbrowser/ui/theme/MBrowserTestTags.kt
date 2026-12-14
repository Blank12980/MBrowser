package app.mbrowser.ui.theme

/**
 * Shared Compose semantics test tags for UI unit tests and instrumentation E2E tests.
 */
object MBrowserTestTags {
    // Bottom dock & browser shell
    const val BOTTOM_DOCK = "mb_bottom_dock"
    const val DOCK_ADDRESS_PILL = "mb_dock_address_pill"
    const val DOCK_SITE_INFO_BUTTON = "mb_dock_site_info_button"
    const val DOCK_RELOAD_OR_STOP_BUTTON = "mb_dock_reload_or_stop_button"
    const val DOCK_BACK_BUTTON = "mb_dock_back_button"
    const val DOCK_FORWARD_BUTTON = "mb_dock_forward_button"
    const val DOCK_TABS_BUTTON = "mb_dock_tabs_button"
    const val DOCK_AGENT_BUTTON = "mb_dock_agent_button"
    const val DOCK_MENU_BUTTON = "mb_dock_menu_button"
    const val NEW_TAB_HOME_SURFACE = "mb_new_tab_home_surface"
    const val HOME_CUSTOMIZE_BUTTON = "mb_home_customize_button"
    const val PAGE_LOADER_OVERLAY = "mb_page_loader_overlay"
    const val PAGE_LOADER_SHOW_NOW_BUTTON = "mb_page_loader_show_now_button"
    const val READER_MODE_SURFACE = "mb_reader_mode_surface"
    const val TRANSLATION_BAR_STRIP = "mb_translation_bar_strip"

    // Address editor & Tabs
    const val ADDRESS_EDITOR_INPUT = "mb_address_editor_input"
    const val ADDRESS_EDITOR_SUBMIT = "mb_address_editor_submit"
    const val TABS_NEW_NORMAL_BUTTON = "mb_tabs_new_normal_button"
    const val TABS_NEW_PRIVATE_BUTTON = "mb_tabs_new_private_button"
    const val TABS_UNDO_CLOSE_BUTTON = "mb_tabs_undo_close_button"

    // Menu & Dialog sheets
    const val BROWSER_MENU_SHEET = "mb_browser_menu_sheet"
    const val MENU_BOOKMARK_TILE = "mb_menu_bookmark_tile"
    const val MENU_SAVE_OFFLINE_TILE = "mb_menu_save_offline_tile"
    const val MENU_READER_TILE = "mb_menu_reader_tile"
    const val MENU_TRANSLATE_TILE = "mb_menu_translate_tile"
    const val MENU_LIBRARY_TILE = "mb_menu_library_tile"
    const val MENU_SETTINGS_TILE = "mb_menu_settings_tile"
    const val MENU_MODELS_TILE = "mb_menu_models_tile"
    const val SITE_INFO_SHEET = "mb_site_info_sheet"
    const val TRANSLATOR_SHEET = "mb_translator_sheet"
    const val READER_SETTINGS_SHEET = "mb_reader_settings_sheet"

    // Library & Books
    const val LIBRARY_SCREEN = "mb_library_screen"
    const val LIBRARY_SEARCH_FIELD = "mb_library_search_field"
    const val LIBRARY_BOOKS_SECTION = "mb_library_books_section"

    // Settings hub & subscreens
    const val SETTINGS_HUB_SCREEN = "mb_settings_hub_screen"
    const val SETTINGS_LANGUAGE_ROW = "mb_settings_language_row"
    const val LANGUAGE_PICKER_SHEET = "mb_language_picker_sheet"
    const val DATA_MEMORY_SCREEN = "mb_data_memory_screen"
    const val PRIVACY_PROXY_SCREEN = "mb_privacy_proxy_screen"
    const val PROFILES_SUBSCREEN = "mb_profiles_subscreen"
    const val APPEARANCE_SUBSCREEN = "mb_appearance_subscreen"

    // AI Agent, Models & Stats
    const val AI_HUB_SCREEN = "mb_ai_hub_screen"
    const val TRANSLATION_SETTINGS_SCREEN = "mb_translation_settings_screen"
    const val AGENT_SCREEN = "mb_agent_screen"
    const val AGENT_INPUT_FIELD = "mb_agent_input_field"
    const val AGENT_SEND_BUTTON = "mb_agent_send_button"
    const val AGENT_NEW_CHAT_BUTTON = "mb_agent_new_chat_button"
    const val AGENT_HISTORY_BUTTON = "mb_agent_history_button"
    const val MODELS_SCREEN = "mb_models_screen"
    const val AI_STATS_SCREEN = "mb_ai_stats_screen"

    // Local Document Viewer
    const val LOCAL_DOCUMENT_SCREEN = "mb_local_document_screen"
    const val LOCAL_DOC_SEARCH_FIELD = "mb_local_doc_search_field"

    // Level 1 integrations
    const val FIND_IN_PAGE_BAR = "mb_find_in_page_bar"
    const val FIND_IN_PAGE_INPUT = "mb_find_in_page_input"
    const val FIND_IN_PAGE_COUNT = "mb_find_in_page_count"
    const val FIND_IN_PAGE_NEXT = "mb_find_in_page_next"
    const val FIND_IN_PAGE_PREV = "mb_find_in_page_prev"
    const val FIND_IN_PAGE_CLOSE = "mb_find_in_page_close"
    const val BIOMETRIC_LOCK_GATE = "mb_biometric_lock_gate"
    const val BIOMETRIC_UNLOCK_BUTTON = "mb_biometric_unlock_button"
    const val ADBLOCK_UPDATE_LISTS_BUTTON = "mb_adblock_update_lists_button"
    const val SITE_ZOOM_ROW = "mb_site_zoom_row"
    const val SEARCH_SUGGESTIONS_LIST = "mb_search_suggestions_list"
}
