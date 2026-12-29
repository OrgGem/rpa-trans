#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
# Run scripts/test-models.sh first to fetch verified Linux binaries.
export SHERPA_ONNX_LIB_DIR="$PWD/target/deps/sherpa-onnx-v2.0.4-linux-x64-shared-lib/lib"
export LD_LIBRARY_PATH="$SHERPA_ONNX_LIB_DIR${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
cargo build --locked --features host-models --lib
mkdir -p target/jni-test
javac -encoding UTF-8 -d target/jni-test android/app/src/main/java/vn/orggem/interpret/Engine.java tests/JniSmoke.java
java -Xcheck:jni -Djava.library.path="${CARGO_TARGET_DIR:-target}/debug" -cp target/jni-test vn.orggem.interpret.JniSmoke
