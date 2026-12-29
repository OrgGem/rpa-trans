#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/dependencies.sh
[[ "$(uname -s)-$(uname -m)" == Linux-x86_64 ]] || { echo 'Requires Linux x86_64.' >&2; exit 1; }
models
fetch linux.tar.bz2 "$base/v2.0.4/sherpa-onnx-v2.0.4-linux-x64-shared-lib.tar.bz2" \
  aa6c181dc00285bb56ad0c9d7dcce77e536d44e265f96cb87da29cc8761ab242
tar -xjf "$DEPS/linux.tar.bz2" -C "$DEPS"
export SHERPA_ONNX_LIB_DIR="$DEPS/sherpa-onnx-v2.0.4-linux-x64-shared-lib/lib"
export LD_LIBRARY_PATH="$SHERPA_ONNX_LIB_DIR${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
cargo test --locked --features host-models --lib -- --include-ignored --test-threads=1
