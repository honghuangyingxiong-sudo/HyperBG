use super::*;

#[test]
fn glass_matches_reference_and_preserves_transparent_channels() {
    let params = glass(
        &[-1.0, 0.0, 0.0, 0.0, 0.8, 0.0, 1.0, 0.0, 0.0, 0.04, 0.0],
        true,
    );
    assert_eq!(params[4], 0.15f32 * 0.99f32);
    assert_eq!(params[5], 1.0);
    assert_eq!(params[21], 80.0f32 * 1.008f32);
    assert_eq!(params[28], 1.8f32 * 1.01f32);
    assert_eq!(params[34], 0.04);
    assert_eq!(&params[11..17], &[0.0; 6]);
    let off = glass(&[50.0; 11], false);
    assert_eq!(off[5], 1.5);
    assert_eq!((off[24], off[28]), (0.0, 0.0));
    assert_eq!(off[35], 50.0);
}

#[test]
fn name_rules_keep_badge_id_exception_and_mixed_flags() {
    for (text, expected) in [
        ("android.view.View", 0),
        ("a.Icon", 3),
        ("SmoothFrameLayout", 4),
        ("BadgeCardView", 5),
        ("show_app_badge_card", 1),
        ("buttonRoundRectDrawable", 15),
        ("roundRect", 8),
        ("卡片", -1),
    ] {
        assert_eq!(
            classify(&text.encode_utf16().collect::<Vec<_>>()),
            expected,
            "{text}"
        );
    }
}

#[test]
fn transfer_matches_file_and_keeps_input_offset() {
    use std::fs::{read, remove_file, File};
    use std::io::{Seek, SeekFrom, Write};
    use std::os::fd::AsRawFd;
    let temp = std::env::temp_dir();
    let id = std::process::id();
    let src = temp.join(format!("hbg-src-{id}"));
    let dest = temp.join(format!("hbg-out-{id}"));
    let mut a = File::options()
        .create_new(true)
        .read(true)
        .write(true)
        .open(&src)
        .unwrap();
    let b = File::options()
        .create_new(true)
        .write(true)
        .open(&dest)
        .unwrap();
    let bytes = vec![81u8; 2_100_021];
    a.write_all(&bytes).unwrap();
    a.seek(SeekFrom::Start(27)).unwrap();
    let good = transfer(a.as_raw_fd(), b.as_raw_fd(), bytes.len() as i64);
    let offset = a.stream_position().unwrap();
    let data = read(&dest).unwrap();
    let short = transfer(a.as_raw_fd(), b.as_raw_fd(), bytes.len() as i64 + 1);
    remove_file(src).unwrap();
    remove_file(dest).unwrap();
    assert!(good);
    assert!(!short);
    assert_eq!(offset, 27);
    assert!(data == bytes);
}
