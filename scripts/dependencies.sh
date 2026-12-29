#!/usr/bin/env bash
# Sourced by build-android.sh and test-models.sh, from the repository root.
set -euo pipefail
DEPS="$PWD/target/deps"
mkdir -p "$DEPS"
base=https://github.com/k2-fsa/sherpa-onnx/releases/download

verify_hash() {
  if command -v sha256sum >/dev/null; then
    printf '%s  %s\n' "$1" "$2" | sha256sum --check --status
  else
    printf '%s  %s\n' "$1" "$2" | shasum -a 256 -c - >/dev/null
  fi
}

fetch() {
  local file="$DEPS/$1" url="$2" hash="$3"
  if [[ -f "$file" ]] && verify_hash "$hash" "$file"; then return; fi
  curl -fSL --retry 3 --proto '=https' --proto-redir '=https' "$url" -o "$file.part"
  verify_hash "$hash" "$file.part" || { echo "SHA-256 mismatch: $1" >&2; exit 1; }
  mv "$file.part" "$file"
}

models() {
  fetch camp.onnx "$base/speaker-recongition-models/3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx" \
    53cab20ba8f2eb2f6e2d89ecc18e88ef3222169b61b4419cbc13666744a4574b
  fetch vox.tar.bz2 "$base/speech-enhancement-models/sherpa-onnx-voxlock-int8.tar.bz2" \
    bcb947f9e8676d3e963f6048b0088505c84f0843bfdc88cb26dde3264d81570b
  tar -xjf "$DEPS/vox.tar.bz2" -C "$DEPS"
  export SPEAKER_MODEL="$DEPS/camp.onnx"
  export VOX_DIR="$DEPS/sherpa-onnx-voxlock-int8"
  export SPEAKER_TEST_WAV_DIR="$VOX_DIR/test_wavs"
}
