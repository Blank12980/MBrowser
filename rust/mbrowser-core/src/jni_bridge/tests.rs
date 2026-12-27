use super::{lock_or_recover, Mutex};

#[test]
fn jni_guard_turns_a_panic_into_the_default_value() {
    let value: i64 = jni_guard!(-1, {
        if std::hint::black_box(true) {
            panic!("ожидаемая паника теста");
        }
        5
    });
    assert_eq!(value, -1);
    let fine: i64 = jni_guard!(-1, { 5 });
    assert_eq!(fine, 5);
}

#[test]
fn lock_or_recover_survives_a_poisoned_mutex() {
    let mutex = std::sync::Arc::new(Mutex::new(1));
    let poisoner = mutex.clone();
    let _ = std::thread::spawn(move || {
        let _guard = poisoner.lock().unwrap();
        panic!("отравляем замок");
    })
    .join();
    assert!(mutex.is_poisoned());
    *lock_or_recover(&mutex) += 1;
    assert_eq!(*lock_or_recover(&mutex), 2);
}

#[test]
fn error_json_serialization_escapes_quotes_and_backslashes() {
    let raw_msg = r#"bad "input"\path"#;
    let json_str = serde_json::json!({ "error": raw_msg }).to_string();
    let parsed: serde_json::Value = serde_json::from_str(&json_str).expect("valid JSON");
    assert_eq!(parsed["error"].as_str(), Some(raw_msg));
}
