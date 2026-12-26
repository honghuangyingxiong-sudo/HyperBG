use super::*;

#[test]
fn parses_both_clock_formats_and_pre_epoch() {
    assert_eq!(millis(b"1970-01-01T00:00:00.000"), Some(0));
    assert_eq!(millis(b"1969-12-31T23:59:59.999"), Some(-1));
    assert_eq!(millis(b"2000-01-01 00:00:00.000"), Some(946684800000));
    assert_eq!(millis(b"2000-02-29 12:34:56.789"), Some(951827696789));
    assert_eq!(millis(b"0000-01-01T00:00:00.000"), Some(-62167219200000));
}

#[test]
fn rejects_bad_calendar_dates_and_incomplete_times() {
    for stamp in [
        "1900-02-29T00:00:00.000",
        "2025-04-31T00:00:00.000",
        "2025-00-02T00:00:00.000",
        "2025-02-00T00:00:00.000",
        "2001-01-01T24:00:00.000",
        "2001-01-01T00:60:00.000",
        "2001-01-01T00:00:60.000",
        "2001-01-01T00:00:00.00a",
        "2001-01-01T00:00:00.00",
        "2001-01-01X00:00:00.000",
    ] {
        assert_eq!(millis(stamp.as_bytes()), None, "{stamp}");
    }
}

#[test]
fn preserves_positions_of_invalid_rows_and_checks_lengths() {
    let mut dst = [1_i64; 3];
    let input = b"1969-12-31T23:59:59.9991900-02-29T00:00:00.0001970-01-01T00:00:00.002";
    assert!(convert(input, &mut dst));
    assert_eq!(dst, [-1, i64::MIN, 2]);
    assert!(!convert(&input[..22], &mut dst));
}
