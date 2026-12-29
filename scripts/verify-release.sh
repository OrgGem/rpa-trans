#!/usr/bin/env bash
# Offline checks on the final APK. Does not sign, align or modify the archive.
set -euo pipefail
export LC_ALL=C
fail() { printf 'Release check failed: %s\n' "$*" >&2; exit 1; }
if [[ $# -lt 1 || $# -gt 2 || ( $# -eq 2 && ${2:-} != --unsigned ) ]]; then
  echo "Usage: $0 path/to/release.apk [--unsigned]" >&2
  exit 2
fi
apk=$1
[[ $apk == /* ]] || apk="$PWD/$apk"
[[ -s $apk ]] || fail "Missing APK: $apk"
assets="$(cd "$(dirname "$0")/.." && pwd)/android/app/src/main/assets"
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:?Set ANDROID_HOME or ANDROID_SDK_ROOT}}
tools="$sdk/build-tools/35.0.0"
ndk=${ANDROID_NDK_HOME:-$sdk/ndk/27.3.13750724}
elf=readelf
for tool in "$ndk"/toolchains/llvm/prebuilt/*/bin/llvm-readelf; do
  if [[ -x $tool ]]; then elf=$tool; break; fi
done
command -v "$elf" >/dev/null || fail 'Install the Android NDK or readelf.'
tmp=$(mktemp -d "${TMPDIR:-/tmp}/rpa-release.XXXXXXXX")
trap 'rm -rf "$tmp"' EXIT

if [[ ${2:-} == --unsigned ]]; then
  echo 'CI only: APK signature check skipped.'
else
  "$tools/apksigner" verify --verbose "$apk"
fi
"$tools/zipalign" -c -P 16 4 "$apk"
"$tools/aapt" dump badging "$apk" > "$tmp/badging"
grep -q "^package: name='vn[.]orggem[.]interpret'" "$tmp/badging" || fail 'Unexpected application ID.'
if grep -q '^application-debuggable' "$tmp/badging"; then fail 'Debuggable APK.'; fi
grep -Fxq "native-code: 'arm64-v8a'" "$tmp/badging" || fail 'Expected arm64-v8a only.'

for name in libonnxruntime.so libsherpa-onnx-c-api.so libinterpreter.so libjingle_peerconnection_so.so; do
  unzip -p "$apk" "lib/arm64-v8a/$name" > "$tmp/$name" || fail "Missing $name"
  "$elf" -h "$tmp/$name" > "$tmp/header"
  grep -Eq 'Machine: +AArch64' "$tmp/header" || fail "Unexpected architecture: $name"
done
"$elf" --wide --dyn-syms "$tmp/libinterpreter.so" |
  awk '$4=="FUNC" && $5=="GLOBAL" && $6=="DEFAULT" && $7!="UND" {print $8}' > "$tmp/exports"
for method in start push stop pcmLevel; do
  grep -Fxq "Java_vn_orggem_interpret_Engine_$method" "$tmp/exports" || fail "Missing JNI export: $method"
done

# Inspect definitions in the final DEX. String literals and unit tests on the
# unminified classpath do not prove that JNI_OnLoad can find its Java bootstrap.
"$tools/dexdump" -n "$apk" | awk -F"'" '
  /Class descriptor/ {
    owner = $2
    engine = (owner == "Lvn/orggem/interpret/Engine;")
    next
  }
  owner == "Lorg/jni_zero/JniZero;" {
    if (/^ +name +:/) name = $2
    if (/^ +type +:/) descriptor = $2
    if (/^ +access +:/ && /STATIC/ && !/ABSTRACT|NATIVE/) print owner, name, descriptor, "static"
    next
  }
  owner ~ /^Lorg\/webrtc\/audio\/(JavaAudioDeviceModule|WebRtcAudioTrack|WebRtcAudioRecord);$/ {
    if (/^ +name +:/) name = $2
    if (/^ +type +:/) print owner, name, $2
    next
  }
  !engine { next }
  /^ +name +:/ { name = $2 }
  /^ +type +:/ { descriptor = $2 }
  /^ +access +:/ && !/ABSTRACT/ {
    if (/STATIC/ && name != "pcmLevel") next
    print name descriptor, (/NATIVE/ ? "native" : "callback")
  }
' > "$tmp/methods"
while IFS= read -r signature; do
  grep -Fxq "$signature" "$tmp/methods" || fail "Missing or changed JNI method or WebRTC field: $signature"
done <<'METHODS'
Lorg/jni_zero/JniZero; init ()[Ljava/lang/Object; static
start(Ljava/lang/String;IIZLjava/lang/String;)J native
push(J[B)Z native
stop(J)V native
pcmLevel([B)I native
onStatus(ILjava/lang/String;)V callback
onText(IZLjava/lang/String;)V callback
onVoice([B)V callback
Lorg/webrtc/audio/JavaAudioDeviceModule; audioInput Lorg/webrtc/audio/WebRtcAudioRecord;
Lorg/webrtc/audio/JavaAudioDeviceModule; audioOutput Lorg/webrtc/audio/WebRtcAudioTrack;
Lorg/webrtc/audio/WebRtcAudioRecord; audioRecord Landroid/media/AudioRecord;
Lorg/webrtc/audio/WebRtcAudioTrack; audioTrack Landroid/media/AudioTrack;
METHODS

config="$(cd "$(dirname "$0")" && pwd)/session.json"
unzip -p "$apk" assets/session.json | cmp -s "$config" - || fail 'Missing or incorrect session configuration.'
for model in camp.onnx enroll.onnx chunk_int8.onnx; do
  [[ -s $assets/$model ]] || fail "Missing original model: $model"
  unzip -p "$apk" "assets/$model" | cmp -s "$assets/$model" - || fail "Model mismatch: $model"
done
echo "APK checks passed: $apk"
