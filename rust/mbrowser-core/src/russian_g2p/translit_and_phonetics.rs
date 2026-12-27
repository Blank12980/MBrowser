use super::numbers::verbalize_integer_str;
use super::{
    devoice_obstruent, is_always_hard, is_palatalizable, is_ru_vowel, is_voiced_obstruent,
    is_voiceless_obstruent, lookup_sorted, lookup_stress, voice_obstruent, LATIN_LEXICON,
    UNSTRESSED_CLITICS,
};

pub(super) fn transliterate_latin_token(token: &str) -> String {
    let lower = token.to_lowercase();
    if let Some(hit) = lookup_sorted(LATIN_LEXICON, &lower) {
        return hit.to_string();
    }

    // Separate interleaved alpha and digit runs (e.g., Qwen3, v2, H2O, gpt4o).
    let has_alpha = token.chars().any(|c| c.is_alphabetic());
    let has_digit = token.chars().any(|c| c.is_ascii_digit());
    if has_alpha && has_digit {
        let mut parts = Vec::new();
        let mut start = 0usize;
        let mut cur_is_digit: Option<bool> = None;
        for (idx, ch) in token.char_indices() {
            let is_d = ch.is_ascii_digit();
            if cur_is_digit.is_some_and(|prev| prev != is_d) {
                let seg = &token[start..idx];
                parts.push(if !is_d {
                    verbalize_integer_str(seg, false)
                } else {
                    transliterate_latin_token(seg)
                });
                start = idx;
            }
            cur_is_digit = Some(is_d);
        }
        let tail = &token[start..];
        if !tail.is_empty() {
            parts.push(if cur_is_digit == Some(true) {
                verbalize_integer_str(tail, false)
            } else {
                transliterate_latin_token(tail)
            });
        }
        return parts.join(" ");
    }

    // All-uppercase short consonant-heavy acronyms (PDF, VPN, USB, SDK, etc.) -> letter names.
    let all_upper = (2..=5).contains(&token.len()) && token.chars().all(|c| c.is_ascii_uppercase());
    let has_vowel = lower.chars().any(|c| matches!(c, 'a' | 'e' | 'i' | 'o' | 'u' | 'y'));
    if all_upper && !has_vowel {
        return lower
            .chars()
            .map(latin_letter_name)
            .collect::<Vec<_>>()
            .join(" ");
    }

    digraph_latin_to_cyrillic(&lower)
}

fn latin_letter_name(ch: char) -> &'static str {
    match ch {
        'a' => "эй",
        'b' => "би",
        'c' => "си",
        'd' => "ди",
        'e' => "и",
        'f' => "эф",
        'g' => "джи",
        'h' => "эйч",
        'i' => "ай",
        'j' => "джей",
        'k' => "кей",
        'l' => "эл",
        'm' => "эм",
        'n' => "эн",
        'o' => "оу",
        'p' => "пи",
        'q' => "кью",
        'r' => "эр",
        's' => "эс",
        't' => "ти",
        'u' => "ю",
        'v' => "ви",
        'w' => "дабл ю",
        'x' => "экс",
        'y' => "вай",
        'z' => "зэт",
        _ => "",
    }
}

fn digraph_latin_to_cyrillic(lower: &str) -> String {
    let bytes = lower.as_bytes();
    let mut out = String::with_capacity(lower.len() * 2);
    let mut i = 0;
    while i < bytes.len() {
        let rest = &lower[i..];
        let (piece, step) = if rest.starts_with("tion") {
            ("шн", 4)
        } else if rest.starts_with("sion") {
            ("жн", 4)
        } else if rest.starts_with("sh") {
            ("ш", 2)
        } else if rest.starts_with("ch") {
            ("ч", 2)
        } else if rest.starts_with("zh") {
            ("ж", 2)
        } else if rest.starts_with("th") {
            ("с", 2)
        } else if rest.starts_with("ph") {
            ("ф", 2)
        } else if rest.starts_with("kh") {
            ("х", 2)
        } else if rest.starts_with("ck") {
            ("к", 2)
        } else if rest.starts_with("qu") {
            ("кв", 2)
        } else if rest.starts_with("ee") || rest.starts_with("ea") {
            ("и", 2)
        } else if rest.starts_with("oo") {
            ("у", 2)
        } else if rest.starts_with("ai") || rest.starts_with("ay") {
            ("эй", 2)
        } else {
            let single = match bytes[i] {
                b'a' => "а",
                b'b' => "б",
                b'c' => match bytes.get(i + 1) {
                    Some(b'e' | b'i' | b'y') => "с",
                    _ => "к",
                },
                b'd' => "д",
                b'e' => "е",
                b'f' => "ф",
                b'g' => "г",
                b'h' => "х",
                b'i' => "и",
                b'j' => "дж",
                b'k' => "к",
                b'l' => "л",
                b'm' => "м",
                b'n' => "н",
                b'o' => "о",
                b'p' => "п",
                b'q' => "к",
                b'r' => "р",
                b's' => "с",
                b't' => "т",
                b'u' => "у",
                b'v' => "в",
                b'w' => "в",
                b'x' => "кс",
                b'y' => "и",
                b'z' => "з",
                _ => "",
            };
            (single, 1)
        };
        out.push_str(piece);
        i += step;
    }
    out
}

pub(super) fn append_cyrillic_word_ipa(raw_word: &str, out: &mut String) {
    let (clean, explicit_stress) = parse_word_and_explicit_stress(raw_word);
    if clean.is_empty() {
        return;
    }
    if UNSTRESSED_CLITICS.binary_search(&clean.as_str()).is_ok() {
        render_phonemes(&clean, None, out);
        return;
    }
    let phonetic_word = apply_lexical_word_forms(&clean);
    let stress_vowel_idx = determine_stress_vowel(&clean, &phonetic_word, explicit_stress);
    render_phonemes(&phonetic_word, stress_vowel_idx, out);
}

fn parse_word_and_explicit_stress(raw: &str) -> (String, Option<usize>) {
    let mut clean = String::with_capacity(raw.len());
    let mut explicit_vowel_idx: Option<usize> = None;
    let mut vowel_count = 0usize;
    let mut next_is_stressed = false;

    for ch in raw.chars() {
        if ch == '\u{0301}' {
            if vowel_count > 0 {
                explicit_vowel_idx = Some(vowel_count - 1);
            }
            continue;
        }
        if ch == '+' {
            next_is_stressed = true;
            continue;
        }
        for lc in ch.to_lowercase() {
            if lc == 'ё' {
                explicit_vowel_idx = Some(vowel_count);
            }
            if is_ru_vowel(lc) {
                if next_is_stressed {
                    explicit_vowel_idx = Some(vowel_count);
                    next_is_stressed = false;
                }
                vowel_count += 1;
            }
            if lc.is_alphabetic() {
                clean.push(lc);
            }
        }
    }
    (clean, explicit_vowel_idx)
}

fn apply_lexical_word_forms(clean: &str) -> String {
    let mut word = match clean {
        "что" => "што".to_string(),
        "чтобы" => "штобы".to_string(),
        "чтоб" => "штоб".to_string(),
        "конечно" => "канешно".to_string(),
        "скучно" => "скушно".to_string(),
        "нарочно" => "нарошно".to_string(),
        "сегодня" => "сиводня".to_string(),
        _ => clean.to_string(),
    };

    // Adjective/pronoun genitive `-ого` / `-его` -> `-ово` / `-ево`
    // (Cyrillic letters occupy 2 UTF-8 bytes, so check char count instead of byte length).
    let char_len = word.chars().count();
    if (clean == "его" || char_len > 3)
        && !matches!(word.as_str(), "много" | "немного" | "дорого" | "недорого" | "строго")
    {
        if let Some(stem) = word.strip_suffix("ого") {
            word = format!("{stem}ово");
        } else if let Some(stem) = word.strip_suffix("его") {
            word = format!("{stem}ево");
        }
    }

    // Reflexive verb endings `-ться` / `-тся` -> `-ца`.
    if let Some(stem) = word.strip_suffix("ться") {
        word = format!("{stem}ца");
    } else if let Some(stem) = word.strip_suffix("тся") {
        word = format!("{stem}ца");
    }

    // Silent cluster simplifications.
    word.replace("стн", "сн")
        .replace("здн", "зн")
        .replace("лнц", "нц")
        .replace("рдц", "рц")
        .replace("вств", "ств")
}

fn determine_stress_vowel(clean: &str, phonetic: &str, explicit: Option<usize>) -> Option<usize> {
    let total_vowels = phonetic.chars().filter(|&c| is_ru_vowel(c)).count();
    if total_vowels == 0 {
        return None;
    }
    if total_vowels == 1 {
        return Some(0);
    }
    if let Some(idx) = explicit {
        return Some(idx.min(total_vowels - 1));
    }
    if let Some(idx) = lookup_stress(clean) {
        return Some(idx.min(total_vowels - 1));
    }
    // Morphological suffix heuristics on the clean word.
    let suffix_idx = suffix_stress_vowel_index(clean, total_vowels);
    Some(suffix_idx.unwrap_or_else(|| total_vowels.saturating_sub(2)).min(total_vowels - 1))
}

fn suffix_stress_vowel_index(clean: &str, total_vowels: usize) -> Option<usize> {
    const SUFFIXES: &[(&str, usize)] = &[
        ("ировать", 2),
        ("овать", 1),
        ("евать", 1),
        ("ация", 1),
        ("яция", 1),
        ("ение", 1),
        ("ание", 1),
        ("ство", 1),
        ("тель", 1),
        ("ость", 1),
        ("есть", 1),
        ("изм", 1),
        ("ист", 1),
        ("ить", 1),
        ("ать", 1),
        ("ять", 1),
    ];
    for &(suffix, offset_from_end) in SUFFIXES {
        if clean.ends_with(suffix) && clean.len() > suffix.len() {
            let suffix_vowels = suffix.chars().filter(|&c| is_ru_vowel(c)).count();
            if offset_from_end <= total_vowels && suffix_vowels <= total_vowels {
                return Some(total_vowels - offset_from_end.max(suffix_vowels));
            }
        }
    }
    if total_vowels >= 3 {
        Some(total_vowels - 2)
    } else {
        Some(0)
    }
}

fn render_phonemes(word: &str, stress_vowel_idx: Option<usize>, out: &mut String) {
    let mut letters: Vec<char> = word.chars().collect();
    if letters.is_empty() {
        return;
    }

    // Regressive consonant cluster voicing/devoicing and word-final obstruent devoicing.
    for idx in (0..letters.len()).rev() {
        let cur = letters[idx];
        if idx + 1 == letters.len() {
            if is_voiced_obstruent(cur) {
                letters[idx] = devoice_obstruent(cur);
            }
            continue;
        }
        let next = letters[idx + 1];
        if is_voiced_obstruent(cur) && is_voiceless_obstruent(next) {
            letters[idx] = devoice_obstruent(cur);
        } else if is_voiceless_obstruent(cur) && matches!(next, 'б' | 'г' | 'д' | 'ж' | 'з') {
            // Obstruent voicing (not before sonorant or `в`).
            letters[idx] = voice_obstruent(cur);
        } else if is_voiced_obstruent(cur) && matches!(next, 'ь' | 'ъ') && idx + 2 == letters.len() {
            letters[idx] = devoice_obstruent(cur);
        }
    }

    let mut vowel_ordinal = 0usize;
    for idx in 0..letters.len() {
        let ch = letters[idx];
        let prev = idx.checked_sub(1).and_then(|p| letters.get(p).copied());
        let next = letters.get(idx + 1).copied();

        if matches!(ch, 'ь' | 'ъ') {
            continue;
        }

        if is_ru_vowel(ch) {
            let stressed = stress_vowel_idx == Some(vowel_ordinal);
            vowel_ordinal += 1;

            let need_j = matches!(ch, 'е' | 'ё' | 'ю' | 'я')
                && match prev {
                    None => true,
                    Some(p) => is_ru_vowel(p) || matches!(p, 'ь' | 'ъ'),
                };
            if need_j {
                out.push('j');
            }
            if stressed {
                out.push('ˈ');
            }
            let ipa_v = match ch {
                'а' => "a",
                'о' => if stressed { "o" } else { "a" },
                'у' => "u",
                'э' => "ɛ",
                'ы' => "ɨ",
                'и' => {
                    if prev.is_some_and(is_always_hard) {
                        "ɨ"
                    } else {
                        "i"
                    }
                }
                'ё' => "o",
                'ю' => "u",
                'е' => {
                    if stressed || need_j || prev.is_some_and(is_always_hard) {
                        "e"
                    } else {
                        "i"
                    }
                }
                'я' => {
                    if stressed || need_j {
                        "a"
                    } else {
                        "i"
                    }
                }
                _ => "",
            };
            out.push_str(ipa_v);
            continue;
        }

        // Consonants
        let next_softens = matches!(next, Some('е' | 'ё' | 'и' | 'ю' | 'я' | 'ь'));
        let soft = is_palatalizable(ch) && next_softens;
        let ipa_c = match ch {
            'б' => "b",
            'в' => "v",
            'г' => "ɡ",
            'д' => "d",
            'ж' => "ʐ",
            'з' => "z",
            'й' => "j",
            'к' => "k",
            'л' => if soft { "l" } else { "ɫ" },
            'м' => "m",
            'н' => "n",
            'п' => "p",
            'р' => "r",
            'с' => "s",
            'т' => "t",
            'ф' => "f",
            'х' => "x",
            'ц' => "ts",
            'ч' => "tɕ",
            'ш' => "ʂ",
            'щ' => "ɕː",
            _ => "",
        };
        out.push_str(ipa_c);
        if soft {
            out.push('ʲ');
        }
    }
}

