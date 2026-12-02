#!/usr/bin/env bash
# Builds the debug-only Oxigraph spike library (VaultSearch crates/vault-graph) for arm64-v8a, strips it,
# copies it to app/src/debug/jniLibs/ (gitignored) and regenerates the Kotlin bindings.
# assembleDebug / packageDebug fail if the .so is missing from jniLibs or from the APK.
#   tools/build-vault-graph.sh [mem|rocksdb] [VaultSearch checkout, default ../VaultSearch-oxigraph]
# Needs: rustup target aarch64-linux-android, cargo-ndk, ANDROID_NDK_HOME, and for `rocksdb` a libclang
# (LIBCLANG_PATH) for bindgen.
set -euo pipefail
variant="${1:-mem}"
vs="${2:-$(cd "$(dirname "$0")/../.." && pwd)/VaultSearch-oxigraph}"
here="$(cd "$(dirname "$0")/.." && pwd)"
feat=()
[ "$variant" = rocksdb ] && { feat=(--features rocksdb); export CXXSTDLIB=c++_static; }  # static libc++: no libc++_shared.so to ship
cd "$vs"
cargo ndk -t arm64-v8a -P 30 -o "$here/app/src/debug/jniLibs" build --release -p vault-graph "${feat[@]}"
"$ANDROID_NDK_HOME"/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip --strip-unneeded \
  "$here/app/src/debug/jniLibs/arm64-v8a/libvault_graph.so"
tmp="$(mktemp -d)"
cargo run -q -p vault-graph --bin uniffi-bindgen -- generate \
  --library "$here/app/src/debug/jniLibs/arm64-v8a/libvault_graph.so" --language kotlin \
  --out-dir "$tmp" --config crates/vault-graph/uniffi.toml --no-format
cp "$tmp/com/pawelkat/vaultgraph/vault_graph.kt" "$here/app/src/debug/java/com/pawelkat/vaultgraph/vault_graph.kt"
ls -l "$here/app/src/debug/jniLibs/arm64-v8a/libvault_graph.so"
