#![cfg_attr(not(test), no_std)]

// No allocator, I/O, or std runtime in the APK. Parse failures are normal
// return values. This handler is only for internal invariant violations.
#[cfg(not(test))]
#[panic_handler]
fn panic(_: &core::panic::PanicInfo<'_>) -> ! {
    extern "C" {
        fn abort() -> !;
    }
    unsafe { abort() }
}

#[cfg(test)]
mod tests;

// Only 23-byte UTC timestamps reach this boundary, never messages or identifiers.
const WIDTH: usize = 23;

fn number(bytes: &[u8]) -> Option<i64> {
    bytes.iter().try_fold(0, |v, &b| {
        b.is_ascii_digit().then(|| v * 10 + i64::from(b - b'0'))
    })
}

fn millis(s: &[u8]) -> Option<i64> {
    if s.len() != WIDTH
        || s[4] != b'-'
        || s[7] != b'-'
        || !matches!(s[10], b'T' | b' ')
        || s[13] != b':'
        || s[16] != b':'
        || s[19] != b'.'
    {
        return None;
    }
    let y = number(&s[..4])?;
    let m = number(&s[5..7])? as usize;
    let d = number(&s[8..10])?;
    let hr = number(&s[11..13])?;
    let min = number(&s[14..16])?;
    let sec = number(&s[17..19])?;
    let ms = number(&s[20..])?;
    const START: [i64; 13] = [0, 31, 59, 90, 120, 151, 181, 212, 243, 273, 304, 334, 365];
    let leap = i64::from(y % 4 == 0 && (y % 100 != 0 || y % 400 == 0));
    if !(1..=12).contains(&m) || hr > 23 || min > 59 || sec > 59 {
        return None;
    }
    let month_days = START[m] - START[m - 1] + if m == 2 { leap } else { 0 };
    if !(1..=month_days).contains(&d) {
        return None;
    }
    // Proleptic Gregorian calendar including year 0000 (java.time.LocalDateTime).
    let prior = y - 1;
    let days = prior * 365 + prior.div_euclid(4) - prior.div_euclid(100) + prior.div_euclid(400)
        - 719162
        + START[m - 1]
        + if m > 2 { leap } else { 0 }
        + d
        - 1;
    Some((((days * 24 + hr) * 60 + min) * 60 + sec) * 1000 + ms)
}

fn convert(input: &[u8], out: &mut [i64]) -> bool {
    if out.len().checked_mul(WIDTH) != Some(input.len()) {
        return false;
    }
    for (stamp, result) in input.chunks_exact(WIDTH).zip(out) {
        *result = millis(stamp).unwrap_or(i64::MIN);
    }
    true
}

/// # Safety
/// JNI holds separate live buffers for the duration of this call. The input has
/// len bytes, the aligned, writable output has count elements. Neither escapes.
#[no_mangle]
pub unsafe extern "C" fn hyperbg_convert(
    input: *const u8,
    len: usize,
    out: *mut i64,
    count: usize,
) -> bool {
    if input.is_null() || out.is_null() || !(1..=1024).contains(&count) || len != WIDTH * count {
        return false;
    }
    unsafe {
        convert(
            core::slice::from_raw_parts(input, len),
            core::slice::from_raw_parts_mut(out, count),
        )
    }
}
