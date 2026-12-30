#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
variant=${1:-debug}
edition=${2:-full}
usage() { echo "Usage: $0 [debug|release|release-unsigned] [full|api]" >&2; exit 2; }
[[ $# -le 2 ]] || usage
case "$edition" in
  full) api=false; output="$PWD/android/app/build" ;;
  api) api=true; output="$PWD/android/app/build/api" ;;
  *) usage ;;
esac
case "$variant" in
  debug|release-unsigned) ;;
  release)
    : "${RPA_TRANS_KEYSTORE:?Set an absolute path to the private release keystore}"
    : "${RPA_TRANS_PASSWORD_FILE:?Set an absolute path to its password file}"
    for file in "$RPA_TRANS_KEYSTORE" "$RPA_TRANS_PASSWORD_FILE"; do
      [[ "$file" = /* && -f "$file" && -s "$file" ]] || {
        echo 'Release signing requires two nonempty files with absolute paths.' >&2
        exit 2
      }
    done
    ;;
  *) usage ;;
esac
: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK directory}"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/27.3.13750724}"
case "$(uname -s)" in
  Linux) host=linux-x86_64 ;;
  Darwin) host=darwin-x86_64 ;;
  *) echo 'Use Bash on Linux or macOS.' >&2; exit 1 ;;
esac
tools="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/$host/bin"
export CC_aarch64_linux_android="$tools/aarch64-linux-android28-clang"
export AR_aarch64_linux_android="$tools/llvm-ar"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CC_aarch64_linux_android"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"
test -x "$CC_aarch64_linux_android" || { echo "Missing Android NDK compiler $CC_aarch64_linux_android" >&2; exit 1; }
rustup target add aarch64-linux-android
if [[ $edition == api ]]; then
  libs="$PWD/android/app/src/api/jniLibs/arm64-v8a"
  mkdir -p "$libs"
  features=(--no-default-features)
else
  source scripts/dependencies.sh
  fetch android.tar.bz2 "$base/v2.0.4/sherpa-onnx-v2.0.4-android.tar.bz2" \
    f173fd0253aba5a2258816a72dc2789e34f9a7ac27d29994e347adb9bdfe7305
  main="$PWD/android/app/src/main"
  libs="$main/jniLibs/arm64-v8a"
  export SHERPA_ONNX_LIB_DIR="$libs"
  mkdir -p "$main/assets" "$libs"
  tar -xjf "$DEPS/android.tar.bz2" -C "$main" \
    ./jniLibs/arm64-v8a/libonnxruntime.so ./jniLibs/arm64-v8a/libsherpa-onnx-c-api.so
  models
  cp "$SPEAKER_MODEL" "$VOX_DIR/enroll.onnx" "$VOX_DIR/chunk_int8.onnx" "$main/assets/"
  features=(--features local-models)
fi
cargo build --locked --lib --release --target aarch64-linux-android "${features[@]}"
cp "${CARGO_TARGET_DIR:-target}/aarch64-linux-android/release/libinterpreter.so" "$libs/"
verify_apk() {
  ./scripts/verify-release.sh "$@" "--$edition"
}
build_tools="$ANDROID_HOME/build-tools/35.0.0"
if [[ "$variant" == debug ]]; then
  (cd android && ./gradlew --no-daemon "-PapiOnly=$api" :app:assembleDebug :app:lintDebug)
  apk="$output/outputs/apk/debug/app-debug.apk"
  "$build_tools/apksigner" verify --verbose "$apk"
  "$build_tools/zipalign" -c -P 16 4 "$apk"
else
  (cd android && ./gradlew --no-daemon "-PapiOnly=$api" :app:assembleRelease :app:lintRelease :app:testReleaseUnitTest)
  output="$output/outputs/apk/release"
  apk="$output/app-release-unsigned.apk"
  verify_apk "$apk" --unsigned
  if [[ "$variant" == release ]]; then
    # AGP already aligned the APK. Signing is local, after Gradle exits, with no
    # raw passwords in command arguments, logs, Gradle properties or the APK.
    pending="$(mktemp -d "$output/.sign.XXXXXXXX")"
    trap 'rm -rf "$pending"' EXIT
    "$build_tools/apksigner" sign --ks "$RPA_TRANS_KEYSTORE" \
      --ks-key-alias "${RPA_TRANS_KEY_ALIAS:-rpa-trans}" \
      --ks-pass "file:$RPA_TRANS_PASSWORD_FILE" --v4-signing-enabled false \
      --out "$pending/app-release.apk" "$apk"
    verify_apk "$pending/app-release.apk"
    apk="$output/app-release.apk"
    mv "$pending/app-release.apk" "$apk"
  fi
fi
echo "$apk"
