use super::*;
use std::cmp::Ordering;

/// Ensures dictionary slice stays strictly sorted (used in unit tests).
#[cfg(test)]
fn is_sorted_lexicon(entries: &[(&str, u8)]) -> bool {
    entries
        .windows(2)
        .all(|w| w[0].0.cmp(w[1].0) == std::cmp::Ordering::Less)
}

#[test]
fn static_tables_are_strictly_sorted() {
    assert!(is_sorted_lexicon(STRESS_DICT));
    assert!(LATIN_LEXICON.windows(2).all(|w| w[0].0.cmp(w[1].0) == Ordering::Less));
    assert!(UNSTRESSED_CLITICS.windows(2).all(|w| w[0] < w[1]));
}

#[test]
fn verbalizes_numbers_decimals_and_percent() {
    assert_eq!(verbalize_integer_str("0", false), "ноль");
    assert_eq!(verbalize_integer_str("12", false), "двенадцать");
    assert_eq!(verbalize_integer_str("2026", false), "две тысячи двадцать шесть");
    assert_eq!(verbalize_integer_str("100500", false), "сто тысяч пятьсот");
    assert_eq!(verbalize_integer_str("1000000", false), "один миллион");

    let ipa = russian_to_ipa("Привет 12, 2026 г. — 99% и -3.14!");
    assert!(ipa.contains("ˈ"));
    assert!(!ipa.chars().any(|c| c.is_ascii_digit()));
    assert!(ipa.contains(','));
    assert!(ipa.contains('!'));
    assert!(ipa.contains("minus") || ipa.contains("mʲˈinus"));
}

#[test]
fn places_stress_and_applies_akanye_and_devoicing() {
    // Молоко -> stresses final `о`, reduces first two `о` to `a`.
    let moloko = russian_to_ipa("молоко");
    assert_eq!(moloko, "maɫakˈo");

    // Дуб -> final voiced `б` devoiced to `p`.
    assert_eq!(russian_to_ipa("дуб"), "dˈup");

    // Город -> stress on first `о`, second `о` -> `a`, final `д` -> `t`.
    assert_eq!(russian_to_ipa("город"), "ɡˈorat");

    // Lexical reductions: что -> што, конечно -> канешно.
    assert_eq!(russian_to_ipa("что"), "ʂtˈo");
    assert!(russian_to_ipa("конечно").starts_with("kanʲˈeʂn"));

    // Explicit acute accent `\u{0301}` overrides default stress.
    assert_eq!(russian_to_ipa("за\u{0301}мок"), "zˈamak");
    assert_eq!(russian_to_ipa("замо\u{0301}к"), "zamˈok");
}

#[test]
fn transliterates_latin_tech_words_and_acronyms() {
    let android = russian_to_ipa("Android и PDF на YouTube");
    assert!(android.contains("andrˈoit") || android.contains("ˈandr"));
    assert!(android.contains("pʲˈi dʲˈi ˈɛf"));
    assert!(android.contains("jutʲjˈup"));
}

#[test]
fn handles_empty_and_preserves_sentence_punctuation() {
    assert_eq!(russian_to_ipa("   "), "");
    let res = russian_to_ipa("Привет, мир! Как дела?");
    assert!(res.contains(','));
    assert!(res.contains('!'));
    assert!(res.contains('?'));
    assert!(res.starts_with("prʲivʲˈet"));
}

#[test]
fn abbreviations_respect_word_boundaries_and_mixed_tokens_keep_all_letters() {
    let expanded = expand_common_abbreviations("смотреть смартфон БОМБА 10 см и 5 МБ");
    assert!(expanded.contains("смотреть"));
    assert!(expanded.contains("смартфон"));
    assert!(expanded.contains("БОМБА"));
    assert!(expanded.contains("10 сантиметров"));
    assert!(expanded.contains("5 мегабайт"));

    let h2o = transliterate_latin_token("H2O");
    assert!(h2o.contains("два"), "expected digit 2 in {h2o}");
    assert!(h2o.contains('о'), "expected trailing O in {h2o}");

    let gpt4o = transliterate_latin_token("gpt4o");
    assert!(gpt4o.contains("четыре"), "expected digit 4 in {gpt4o}");
    assert!(gpt4o.ends_with('о'), "expected trailing o in {gpt4o}");
}

#[test]
fn wave1_b104_b110_regressions() {
    let ego = russian_to_ipa("его");
    assert!(!ego.contains('ɡ'), "expected genitive 'ево' not /g/: {ego}");
    assert!(ego.contains('v'), "expected /v/ in 'его': {ego}");

    let mp3 = russian_to_ipa("mp3");
    assert!(mp3.contains("trʲ"), "expected 'три' in mp3 IPA: {mp3}");
    assert!(!mp3.contains("mp "), "mp3 must not lose lexicon mapping: {mp3}");

    let minus = russian_to_ipa("−5");
    assert!(minus.contains("mʲˈinus"), "expected unicode minus verbalized: {minus}");

    let huge_dec = verbalize_decimal("99999999999999999999999", "5");
    assert!(huge_dec.contains("целых"));
}

#[test]
fn handles_yo_multisyllable_punctuation_and_empty_inputs() {
    assert_eq!(russian_to_ipa(""), "");
    assert_eq!(russian_to_ipa("..."), "...");
    let yo = russian_to_ipa("ёлка и ещё");
    assert!(yo.contains("ˈo"), "expected stressed ё in {yo}");
    let multi = russian_to_ipa("программирование 100% — хорошо!");
    assert!(multi.contains("ˈ"));
    assert!(multi.contains('%') || multi.contains("pratsˈent") || multi.contains("pratsent"));
}
