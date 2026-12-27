use std::sync::atomic::{AtomicBool, Ordering};

static UI_LANG_IS_RU: AtomicBool = AtomicBool::new(false);

pub fn set_ui_language(lang: &str) {
    let lower = lang.trim().to_ascii_lowercase();
    let is_ru = lower == "ru" || lower.starts_with("ru-") || lower.starts_with("ru_");
    UI_LANG_IS_RU.store(is_ru, Ordering::Relaxed);
}

#[inline]
pub fn is_russian_ui() -> bool {
    UI_LANG_IS_RU.load(Ordering::Relaxed)
}

#[inline]
pub(crate) fn tr<'a>(en: &'a str, ru: &'a str) -> &'a str {
    if is_russian_ui() {
        ru
    } else {
        en
    }
}

#[cfg(test)]
pub(crate) fn lock_ui_lang_for_test() -> std::sync::MutexGuard<'static, ()> {
    use std::sync::{Mutex, OnceLock};
    static LOCK: OnceLock<Mutex<()>> = OnceLock::new();
    LOCK.get_or_init(|| Mutex::new(()))
        .lock()
        .unwrap_or_else(|e| e.into_inner())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn switching_language_updates_tr_output() {
        let _guard = lock_ui_lang_for_test();
        set_ui_language("en");
        assert!(!is_russian_ui());
        assert_eq!(tr("Hello", "Привет"), "Hello");

        set_ui_language("ru-RU");
        assert!(is_russian_ui());
        assert_eq!(tr("Hello", "Привет"), "Привет");

        set_ui_language("ru_RU");
        assert!(is_russian_ui());

        set_ui_language("run");
        assert!(!is_russian_ui());
        set_ui_language("rup-MK");
        assert!(!is_russian_ui());

        set_ui_language("en");
    }
}
