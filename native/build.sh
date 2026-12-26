#!/data/data/com.termux/files/usr/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
sdk=${ANDROID_HOME:-$HOME/android-sdk}
ndk=${ANDROID_NDK_HOME:-$sdk/ndk/29.0.14206865}
bin="$ndk/toolchains/llvm/prebuilt/${NDK_HOST_TAG:-linux-aarch64}/bin"
out=app/build/generated/hyperbgJni/arm64-v8a
target=aarch64-linux-android
cargo build --manifest-path native/logtime/Cargo.toml --target-dir build/rust \
    --release --locked --offline --target "$target"
mkdir -p "$out"
"$bin/aarch64-linux-android33-clang" -std=c11 -Os -Wall -Wextra -Werror -fPIC -shared \
    native/logtime/bridge.c "build/rust/$target/release/libhyperbg_logtime.a" \
    -Wl,-soname,libhyperbg_logtime.so,--gc-sections,--exclude-libs,ALL,-z,defs,-z,max-page-size=16384 \
    -Wl,-z,relro,-z,now -s -o "$out/libhyperbg_logtime.so"

# Keep UI acceleration and diagnostic parsing independently loadable.
cargo build --manifest-path native/render/Cargo.toml --target-dir build/rust \
    --release --locked --offline --target "$target"
"$bin/aarch64-linux-android33-clang" -std=c11 -O2 -Wall -Wextra -Werror -fPIC -shared \
    native/render/bridge.c "build/rust/$target/release/libhyperbg_render.a" \
    -Wl,-soname,libhyperbg_render.so,--gc-sections,--exclude-libs,ALL,-z,defs,-z,max-page-size=16384 \
    -Wl,-z,relro,-z,now -s -llog -o "$out/libhyperbg_render.so"
