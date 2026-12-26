#!/data/data/com.termux/files/usr/bin/bash
# Exercise the production Java class on ART. With 'apk', use the actual R8 DEX
# and library from the signed APK instead of compiling a second copy of the class.
set -euo pipefail
cd "$(dirname "$0")/../.."
sdk=${ANDROID_HOME:-$HOME/android-sdk}
android="$sdk/platforms/android-37.0/android.jar"
mkdir -p build
output=$(mktemp -d "$PWD/build/clock.XXXXXXXX")
class=com.ciallo.hyperbackground.diagnostics.ClockCheck
folder=com/ciallo/hyperbackground/diagnostics
javac --release 11 -cp "$android" -d "$output" "app/src/main/java/$folder/DiagnosticTimes.java" native/check/ClockCheck.java
inputs=("$output/$folder/ClockCheck.class")
cp="$output/check.jar"
mode=${1:-native}
if [ "$mode" = apk ]; then
    apk=app/build/outputs/apk/lite/app-lite.apk
    unzip -p "$apk" lib/arm64-v8a/libhyperbg_logtime.so > "$output/libhyperbg_logtime.so"
    install -m 0444 "$apk" "$output/module.apk"
    cp="$cp:$output/module.apk"
    mode=native
else
    inputs+=("$output/$folder"/DiagnosticTimes*.class)
    if [ "$mode" = native ]; then
        cp app/build/generated/hyperbgJni/arm64-v8a/libhyperbg_logtime.so "$output/"
    fi
fi
java -cp "$sdk/build-tools/36.0.0/lib/d8.jar" com.android.tools.r8.D8 --min-api 33 --lib "$android" --output "$output/check.jar" "${inputs[@]}"
chmod 0444 "$output/check.jar"
if [ "$mode" = native ]; then
    chmod 0555 "$output/libhyperbg_logtime.so"
fi
/apex/com.android.art/bin/dalvikvm64 -Djava.library.path="$output" -cp "$cp" "$class" "$mode"
