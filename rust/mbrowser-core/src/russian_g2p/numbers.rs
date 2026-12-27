pub(super) fn next_unit_is_feminine(chars: &[char], idx: usize) -> bool {
    let mut j = idx;
    while j < chars.len() && chars[j].is_whitespace() {
        j += 1;
    }
    let rest: String = chars[j..].iter().take(10).collect::<String>().to_lowercase();
    rest.starts_with("тысяч")
        || rest.starts_with("копе")
        || rest.starts_with("секунд")
        || rest.starts_with("минут")
        || rest.starts_with("страниц")
}

pub(super) fn verbalize_decimal(int_part: &str, frac_part: &str) -> String {
    let whole_label = match int_part.parse::<u64>() {
        Ok(int_val) => match (int_val % 10, int_val % 100) {
            (1, n) if n != 11 => "целая",
            _ => "целых",
        },
        Err(_) => "целых",
    };
    let whole_words = verbalize_integer_str(int_part, true);
    let frac_trimmed = frac_part.trim_start_matches('0');
    if frac_trimmed.is_empty() {
        return format!("{whole_words} {whole_label} ноль десятых");
    }
    let frac_val = frac_part.parse::<u64>().ok();
    if let Some(fv) = frac_val {
        let scale = match frac_part.len() {
            1 => ("десятая", "десятых"),
            2 => ("сотая", "сотых"),
            3 => ("тысячная", "тысячных"),
            _ => ("", ""),
        };
        if !scale.0.is_empty() && fv <= 999 {
            let frac_words = verbalize_u64(fv, true);
            let unit = match (fv % 10, fv % 100) {
                (1, n) if n != 11 => scale.0,
                _ => scale.1,
            };
            return format!("{whole_words} {whole_label} {frac_words} {unit}");
        }
    }
    let digits_words: Vec<String> = frac_part.chars().map(digit_word).collect();
    format!("{whole_words} точка {}", digits_words.join(" "))
}

fn digit_word(ch: char) -> String {
    match ch {
        '0' => "ноль",
        '1' => "один",
        '2' => "два",
        '3' => "три",
        '4' => "четыре",
        '5' => "пять",
        '6' => "шесть",
        '7' => "семь",
        '8' => "восемь",
        '9' => "девять",
        _ => "",
    }
    .to_string()
}

pub(super) fn verbalize_integer_str(digits: &str, feminine: bool) -> String {
    if digits.len() > 1 && digits.starts_with('0') {
        return digits.chars().map(digit_word).collect::<Vec<_>>().join(" ");
    }
    match digits.parse::<u64>() {
        Ok(n) if n <= 999_999_999 => verbalize_u64(n, feminine),
        _ => digits.chars().map(digit_word).collect::<Vec<_>>().join(" "),
    }
}

pub(super) fn verbalize_u64(n: u64, feminine: bool) -> String {
    if n == 0 {
        return "ноль".to_string();
    }
    let mut parts = Vec::new();
    let millions = n / 1_000_000;
    let thousands = (n / 1_000) % 1_000;
    let units = n % 1_000;

    if millions > 0 {
        parts.push(verbalize_under_thousand(millions, false));
        parts.push(plural_form(millions, "миллион", "миллиона", "миллионов").to_string());
    }
    if thousands > 0 {
        parts.push(verbalize_under_thousand(thousands, true));
        parts.push(plural_form(thousands, "тысяча", "тысячи", "тысяч").to_string());
    }
    if units > 0 {
        parts.push(verbalize_under_thousand(units, feminine));
    }
    parts.join(" ")
}

fn plural_form<'a>(n: u64, one: &'a str, few: &'a str, many: &'a str) -> &'a str {
    let rem100 = n % 100;
    let rem10 = n % 10;
    if (11..=14).contains(&rem100) {
        many
    } else if rem10 == 1 {
        one
    } else if (2..=4).contains(&rem10) {
        few
    } else {
        many
    }
}

fn verbalize_under_thousand(n: u64, feminine: bool) -> String {
    const HUNDREDS: &[&str] = &[
        "", "сто", "двести", "триста", "четыреста", "пятьсот", "шестьсот", "семьсот", "восемьсот",
        "девятьсот",
    ];
    const TENS: &[&str] = &[
        "",
        "",
        "двадцать",
        "тридцать",
        "сорок",
        "пятьдесят",
        "шестьдесят",
        "семьдесят",
        "восемьдесят",
        "девяносто",
    ];
    const TEENS: &[&str] = &[
        "десять",
        "одиннадцать",
        "двенадцать",
        "тринадцать",
        "четырнадцать",
        "пятнадцать",
        "шестнадцать",
        "семнадцать",
        "восемнадцать",
        "девятнадцать",
    ];
    const ONES_M: &[&str] = &[
        "", "один", "два", "три", "четыре", "пять", "шесть", "семь", "восемь", "девять",
    ];
    const ONES_F: &[&str] = &[
        "", "одна", "две", "три", "четыре", "пять", "шесть", "семь", "восемь", "девять",
    ];

    let mut out = Vec::new();
    let h = (n / 100) as usize;
    let rem = n % 100;
    if h > 0 {
        out.push(HUNDREDS[h]);
    }
    if rem >= 20 {
        out.push(TENS[(rem / 10) as usize]);
        let u = (rem % 10) as usize;
        if u > 0 {
            out.push(if feminine { ONES_F[u] } else { ONES_M[u] });
        }
    } else if rem >= 10 {
        out.push(TEENS[(rem - 10) as usize]);
    } else if rem > 0 {
        let u = rem as usize;
        out.push(if feminine { ONES_F[u] } else { ONES_M[u] });
    }
    out.join(" ")
}
