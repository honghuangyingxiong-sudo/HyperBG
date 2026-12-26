#![cfg_attr(not(test), no_std)]
#[cfg(test)]
mod tests;

#[cfg(not(test))]
#[panic_handler]
fn panic(_: &core::panic::PanicInfo<'_>) -> ! {
    extern "C" {
        fn abort() -> !;
    }
    unsafe { abort() }
}

// The GPU owns the actual blur. Keep the original Float operations and order;
// never fold the multiply + add or turn the division into a reciprocal.
fn glass(v: &[f32; 11], highlight: bool) -> [f32; 42] {
    let scale = |base: f32, i: usize| base * (1.0 + v[i] / 100.0);
    [
        0.0,
        2.0,
        0.5,
        0.8,
        scale(0.15, 0),
        (1.0 + v[1] / 100.0).clamp(0.5, 1.5),
        scale(0.3, 2),
        scale(0.2, 3),
        0.0,
        0.0,
        0.0,
        0.0,
        0.0,
        0.0,
        0.0,
        0.0,
        0.0,
        1.36,
        1.0,
        72.0,
        3.8,
        scale(80.0, 4),
        1000.0,
        1.2,
        if highlight { scale(0.6, 5) } else { 0.0 },
        -0.4,
        0.6,
        -0.8,
        if highlight { scale(1.8, 6) } else { 0.0 },
        1.2,
        1.0,
        1.1764706,
        scale(3.0, 7),
        v[8],
        v[9],
        v[10],
        0.0,
        0.0,
        0.0,
        0.0,
        0.0,
        0.0,
    ]
}

// Check immutable names once per cache miss. Non-ASCII case folding stays on ART.
fn classify(text: &[u16]) -> i32 {
    let mut ascii = [0u8; 256];
    if text.len() > ascii.len() {
        return -1;
    }
    for (unit, byte) in text.iter().zip(ascii.iter_mut()) {
        if *unit > 127 {
            return -1;
        }
        *byte = (*unit as u8).to_ascii_lowercase();
    }
    let name = &ascii[..text.len()];
    let mut bits = 0;
    for index in 0..name.len().saturating_sub(2) {
        let s = &name[index..];
        let has = |word: &[u8]| s.starts_with(word);
        match s[0] {
            b'c' if has(b"cardview") => bits |= 4,
            b's' if has(b"smoothframelayout") => bits |= 4,
            b'r' if has(b"roundrect") => bits |= if has(b"roundrectdrawable") { 12 } else { 8 },
            b'b' if has(b"badge") => bits |= 1,
            b'i' if has(b"icon") || has(b"indicator") => bits |= 3,
            b'a' if has(b"avatar") || has(b"arrow") => bits |= 3,
            b'b' if has(b"button") || has(b"bubble") => bits |= 3,
            b's' if has(b"switch")
                || has(b"seekbar")
                || has(b"scrim")
                || has(b"shadow")
                || has(b"snackbar") =>
            {
                bits |= 3
            }
            b'c' if has(b"checkbox") || has(b"chip") || has(b"cursor") => bits |= 3,
            b'r' if has(b"radio") || has(b"ripple") => bits |= 3,
            b'd' if has(b"divider") || has(b"dot") => bits |= 3,
            b'p' if has(b"progress") => bits |= 3,
            b'l' if has(b"loading") => bits |= 3,
            b't' if has(b"tab") || has(b"thumb") || has(b"toast") || has(b"tooltip") => bits |= 3,
            b'h' if has(b"handle") => bits |= 3,
            b'm' if has(b"mask") => bits |= 3,
            _ => {}
        }
    }
    bits
}

// Only borrowed regular-file descriptors from the module's own media sync.
// A non-null offset preserves the input stream for a complete fallback replay.
#[cfg(target_os = "android")]
fn transfer(src: i32, dst: i32, len: i64) -> bool {
    extern "C" {
        fn sendfile(out: i32, input: i32, offset: *mut i64, count: usize) -> isize;
        fn __errno() -> *mut i32;
    }
    if src < 0 || dst < 0 || src == dst || !(1..=200 * 1024 * 1024).contains(&len) {
        return false;
    }
    let mut at = 0i64;
    while at < len {
        let remaining = (len - at) as usize;
        let n = unsafe { sendfile(dst, src, &mut at, remaining) };
        if n < 0 && unsafe { *__errno() } == 4 {
            continue;
        } // EINTR on Android
        if n <= 0 {
            return false;
        }
    }
    at == len
}

/// # Safety
/// The JNI bridge supplies disjoint arrays of 11 input and 42 output floats.
#[no_mangle]
pub unsafe extern "C" fn hb_glass(src: *const [f32; 11], highlight: bool, out: *mut [f32; 42]) {
    unsafe {
        out.write(glass(&*src, highlight));
    }
}

/// # Safety
/// The JNI bridge supplies a live buffer with len UTF-16 units. No reference escapes.
#[no_mangle]
pub unsafe extern "C" fn hb_name(src: *const u16, len: usize) -> i32 {
    if src.is_null() || len > 256 {
        return -1;
    }
    classify(unsafe { core::slice::from_raw_parts(src, len) })
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "C" fn hb_copy(src: i32, dst: i32, len: i64) -> bool {
    transfer(src, dst, len)
}
