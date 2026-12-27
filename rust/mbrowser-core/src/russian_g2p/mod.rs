//! Russian grapheme-to-phoneme (G2P) converter targeting Piper `ru_RU` IPA symbols.
//!
//! Performs number/unit/abbreviation verbalization, Latin/English transliteration,
//! dictionary + morphological stress assignment (`ˈ`), vowel reduction (`аканье`/`иканье`),
//! jotation, palatalization (`ʲ`), consonant cluster assimilation, and final devoicing.


mod lexicon_data;
mod numbers;
mod translit_and_phonetics;

#[cfg(test)]
mod tests;

use lexicon_data::{LATIN_LEXICON, STRESS_DICT, UNSTRESSED_CLITICS};
use numbers::{next_unit_is_feminine, verbalize_decimal, verbalize_integer_str};
use translit_and_phonetics::{append_cyrillic_word_ipa, transliterate_latin_token};

pub(super) fn lookup_sorted<'a>(table: &'a [(&str, &str)], key: &str) -> Option<&'a str> {
    table
        .binary_search_by(|(k, _)| (*k).cmp(key))
        .ok()
        .map(|i| table[i].1)
}

pub(super) fn lookup_stress(key: &str) -> Option<usize> {
    STRESS_DICT
        .binary_search_by(|(k, _)| (*k).cmp(key))
        .ok()
        .map(|i| STRESS_DICT[i].1 as usize)
}

pub(super) fn is_ru_vowel(ch: char) -> bool {
    matches!(
        ch,
        'а' | 'е' | 'ё' | 'и' | 'о' | 'у' | 'ы' | 'э' | 'ю' | 'я'
    )
}

pub(super) fn is_voiced_obstruent(ch: char) -> bool {
    matches!(ch, 'б' | 'в' | 'г' | 'д' | 'ж' | 'з')
}

pub(super) fn devoice_obstruent(ch: char) -> char {
    match ch {
        'б' => 'п',
        'в' => 'ф',
        'г' => 'к',
        'д' => 'т',
        'ж' => 'ш',
        'з' => 'с',
        _ => ch,
    }
}

pub(super) fn voice_obstruent(ch: char) -> char {
    match ch {
        'п' => 'б',
        'ф' => 'в',
        'к' => 'г',
        'т' => 'д',
        'ш' => 'ж',
        'с' => 'з',
        _ => ch,
    }
}

pub(super) fn is_voiceless_obstruent(ch: char) -> bool {
    matches!(ch, 'п' | 'ф' | 'к' | 'т' | 'ш' | 'с' | 'х' | 'ц' | 'ч' | 'щ')
}

pub(super) fn is_always_hard(ch: char) -> bool {
    matches!(ch, 'ж' | 'ш' | 'ц')
}

pub(super) fn is_palatalizable(ch: char) -> bool {
    matches!(
        ch,
        'б' | 'в' | 'г' | 'д' | 'з' | 'к' | 'л' | 'м' | 'н' | 'п' | 'р' | 'с' | 'т' | 'ф' | 'х'
    )
}

const MAX_G2P_INPUT_CHARS: usize = 32_768;

/// Converts any UTF-8 text (Russian + numbers + units + Latin) into Piper `ru_RU` IPA symbols.
pub fn russian_to_ipa(text: &str) -> String {
    if text.trim().is_empty() {
        return String::new();
    }
    let capped = if text.chars().count() > MAX_G2P_INPUT_CHARS {
        let mut end = text.len();
        for (idx, (byte_pos, _)) in text.char_indices().enumerate() {
            if idx == MAX_G2P_INPUT_CHARS {
                end = byte_pos;
                break;
            }
        }
        &text[..end]
    } else {
        text
    };
    let normalized = preprocess_text(capped);
    let mut out = String::with_capacity(normalized.len() * 2);

    let chars: Vec<char> = normalized.chars().collect();
    let mut i = 0;
    while i < chars.len() {
        let ch = chars[i];
        if is_cyrillic_or_stress(ch) {
            let start = i;
            while i < chars.len() && is_cyrillic_or_stress(chars[i]) {
                i += 1;
            }
            let word: String = chars[start..i].iter().collect();
            append_cyrillic_word_ipa(&word, &mut out);
        } else if ch.is_ascii_alphabetic() {
            let start = i;
            while i < chars.len() && chars[i].is_ascii_alphanumeric() {
                i += 1;
            }
            let raw: String = chars[start..i].iter().collect();
            let cyr = transliterate_latin_token(&raw);
            for sub in cyr.split_whitespace() {
                append_cyrillic_word_ipa(sub, &mut out);
                out.push(' ');
            }
            if out.ends_with(' ') && (i >= chars.len() || chars[i] != ' ') {
                out.pop();
            }
        } else if let Some(mapped_punct) = map_punctuation(ch) {
            out.push(mapped_punct);
            i += 1;
        } else if ch.is_whitespace() {
            if !out.is_empty() && !out.ends_with(' ') {
                out.push(' ');
            }
            i += 1;
        } else {
            i += 1;
        }
    }

    collapse_spaces(&out)
}

fn is_cyrillic_or_stress(ch: char) -> bool {
    matches!(ch, 'а'..='я' | 'А'..='Я' | 'ё' | 'Ё' | '\u{0301}' | '+')
}

fn map_punctuation(ch: char) -> Option<char> {
    match ch {
        ',' | '.' | '!' | '?' | ':' | ';' | '-' => Some(ch),
        '—' | '–' => Some('-'),
        '…' => Some('.'),
        _ => None,
    }
}

fn collapse_spaces(s: &str) -> String {
    let mut res = String::with_capacity(s.len());
    let mut prev_space = true;
    for ch in s.chars() {
        if ch == ' ' {
            if !prev_space {
                res.push(' ');
            }
            prev_space = true;
        } else {
            res.push(ch);
            prev_space = false;
        }
    }
    while res.ends_with(' ') {
        res.pop();
    }
    res
}

fn preprocess_text(text: &str) -> String {
    let raw = expand_common_abbreviations(text);
    let chars: Vec<char> = raw.chars().collect();
    let mut out = String::with_capacity(raw.len() + 32);
    let mut i = 0;

    while i < chars.len() {
        let ch = chars[i];
        // Handle negative number `-123` / `−123` if preceded by start/whitespace/open paren.
        if (ch == '-' || ch == '\u{2212}')
            && i + 1 < chars.len()
            && chars[i + 1].is_ascii_digit()
            && (i == 0 || chars[i - 1].is_whitespace() || chars[i - 1] == '(')
        {
            out.push_str(" минус ");
            i += 1;
            continue;
        }

        // Preserve mixed Latin+digit tokens (e.g., mp3, mp4, fb2, H2O, gpt4o) before digit expansion.
        if ch.is_ascii_alphabetic() {
            let start = i;
            while i < chars.len() && chars[i].is_ascii_alphanumeric() {
                i += 1;
            }
            let raw_tok: String = chars[start..i].iter().collect();
            if raw_tok.bytes().any(|b| b.is_ascii_digit()) {
                append_space_if_needed(&mut out);
                out.push_str(&transliterate_latin_token(&raw_tok));
                out.push(' ');
            } else {
                out.push_str(&raw_tok);
            }
            continue;
        }

        if ch.is_ascii_digit() {
            let start = i;
            while i < chars.len() && chars[i].is_ascii_digit() {
                i += 1;
            }
            let int_part: String = chars[start..i].iter().collect();

            // Check decimal separator `.` or `,` immediately followed by digits.
            if i + 1 < chars.len()
                && (chars[i] == '.' || chars[i] == ',')
                && chars[i + 1].is_ascii_digit()
            {
                i += 1;
                let frac_start = i;
                while i < chars.len() && chars[i].is_ascii_digit() {
                    i += 1;
                }
                let frac_part: String = chars[frac_start..i].iter().collect();
                append_space_if_needed(&mut out);
                out.push_str(&verbalize_decimal(&int_part, &frac_part));
                out.push(' ');
            } else {
                append_space_if_needed(&mut out);
                let feminine = next_unit_is_feminine(&chars, i);
                out.push_str(&verbalize_integer_str(&int_part, feminine));
                out.push(' ');
            }
            continue;
        }

        if ch == '%' {
            append_space_if_needed(&mut out);
            out.push_str("процентов ");
            i += 1;
            continue;
        }

        out.push(ch);
        i += 1;
    }

    out
}

pub(super) fn append_space_if_needed(out: &mut String) {
    if !out.is_empty() && !out.ends_with(' ') {
        out.push(' ');
    }
}

fn is_abbrev_boundary_before(ch: Option<char>) -> bool {
    match ch {
        None => true,
        Some(c) => !c.is_alphabetic(),
    }
}

fn is_abbrev_boundary_after(ch: Option<char>) -> bool {
    match ch {
        None => true,
        Some(c) => !c.is_alphabetic() && !c.is_ascii_digit(),
    }
}

fn replace_word_boundary(input: &str, needle: &str, replacement: &str) -> String {
    let mut out = String::with_capacity(input.len());
    let mut rest_idx = 0usize;
    while let Some(rel) = input[rest_idx..].find(needle) {
        let start = rest_idx + rel;
        let end = start + needle.len();
        let prev = input[..start].chars().next_back();
        let next = input[end..].chars().next();
        out.push_str(&input[rest_idx..start]);
        if is_abbrev_boundary_before(prev) && is_abbrev_boundary_after(next) {
            out.push_str(replacement);
        } else {
            out.push_str(needle);
        }
        rest_idx = end;
    }
    out.push_str(&input[rest_idx..]);
    out
}

fn expand_common_abbreviations(input: &str) -> String {
    let mut s = input
        .replace("и т.д.", "и так далее")
        .replace("и т. д.", "и так далее")
        .replace("и т.п.", "и тому подобное")
        .replace("и т. п.", "и тому подобное");
    for (needle, repl) in [
        ("руб.", "рублей"),
        ("тыс.", "тысяч"),
        ("млн", "миллионов"),
        ("млрд", "миллиардов"),
        ("МБ", "мегабайт"),
        ("ГБ", "гигабайт"),
        ("КБ", "килобайт"),
        ("км/ч", "километров в час"),
        ("км", "километров"),
        ("кг", "килограммов"),
        ("см", "сантиметров"),
        ("мм", "миллиметров"),
    ] {
        s = replace_word_boundary(&s, needle, repl);
    }
    s
}

