#!/data/data/com.termux/files/usr/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../.."
sdk=${ANDROID_HOME:-$HOME/android-sdk}
android="$sdk/platforms/android-37.0/android.jar"
d=$(mktemp -d "$PWD/build/render.XXXXXXXX")
apk=app/build/outputs/apk/lite/app-lite.apk
lib=libhyperbg_render.so
unzip -p "$apk" lib/arm64-v8a/$lib > "$d/$lib"
install -m 0444 "$apk" "$d/module.apk"
chmod 0555 "$d/$lib"
mkdir -p "$d/empty"
javac --release 11 -cp "$android" -d "$d" app/src/main/java/com/ciallo/hyperbackground/render/RenderCore.java native/check/RenderCheck.java
java -cp "$sdk/build-tools/36.0.0/lib/d8.jar" com.android.tools.r8.D8 --min-api 33 --lib "$android" --output "$d/check.jar" "$d/RenderCheck.class"
chmod 0444 "$d/check.jar"
run() {
    /apex/com.android.art/bin/dalvikvm64 -Djava.library.path="$1" -cp "$d/check.jar:$d/module.apk" RenderCheck "${@:2}"
}
run "$d/empty" absent
run "$d" native
dd if=/dev/urandom of="$d/in" bs=1048576 count=3 status=none
run "$d" file 3145728 <"$d/in" >"$d/out"
cmp "$d/in" "$d/out"
echo "3 MiB ART descriptor transfer identical"
