use std::time::{SystemTime, UNIX_EPOCH};

fn unix_now_clamped(unit_fn: fn(std::time::Duration) -> i128) -> i64 {
    let now = SystemTime::now();
    let val = match now.duration_since(UNIX_EPOCH) {
        Ok(d) => unit_fn(d),
        Err(err) => -unit_fn(err.duration()),
    };
    val.clamp(i64::MIN as i128, i64::MAX as i128) as i64
}

pub(crate) fn now_millis() -> i64 {
    unix_now_clamped(|d| d.as_millis() as i128)
}

pub(crate) fn now_micros() -> i64 {
    unix_now_clamped(|d| d.as_micros() as i128)
}

pub(crate) fn now_nanos() -> u128 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_nanos())
        .unwrap_or(0)
}

pub(crate) fn now_rfc3339() -> String {
    let secs = unix_now_clamped(|d| d.as_secs() as i128);
    format_rfc3339_secs(secs)
}

pub(crate) fn format_rfc3339_secs(unix_secs: i64) -> String {
    let days = unix_secs.div_euclid(86_400);
    let rem = unix_secs.rem_euclid(86_400);
    let hour = rem / 3_600;
    let minute = (rem % 3_600) / 60;
    let second = rem % 60;
    let (year, month, day) = civil_from_days(days);
    format!("{year:04}-{month:02}-{day:02}T{hour:02}:{minute:02}:{second:02}Z")
}

fn civil_from_days(z: i64) -> (i64, u32, u32) {
    let z = z + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = (z - era * 146_097) as u64;
    let yoe = (doe - doe / 1_460 + doe / 36_524 - doe / 146_096) / 365;
    let y = (yoe as i64) + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let year = y + if m <= 2 { 1 } else { 0 };
    (year, m as u32, d as u32)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn formats_known_unix_timestamps_to_rfc3339() {
        assert_eq!(format_rfc3339_secs(0), "1970-01-01T00:00:00Z");
        assert_eq!(format_rfc3339_secs(1_700_000_000), "2023-11-14T22:13:20Z");
        assert!(now_millis() > 0);
        assert!(now_micros() > 0);
        assert!(now_nanos() > 0);
        assert!(now_rfc3339().ends_with('Z'));
    }
}
