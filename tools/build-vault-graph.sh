#!/usr/bin/env bash
# Builds the debug-only Oxigraph spike library (VaultSearch crates/vault-graph) for arm64-v8a,
# strips it, copies it to app/src/debug/jniLibs/ (gitignored) and regenerates the Kotlin bindings.
# assembleDebug / packageDebug fail if the .so is missing from jniLibs or from the APK.
#   tools/build-vault-graph.sh [mem|rocksdb|both] [VaultSearch checkout, default ../VaultSearch-oxigraph]
# Needs: rustup target aarch64-linux-android, cargo-ndk, ANDROID_NDK_HOME, and for `rocksdb` a libclang
# (LIBCLANG_PATH) for bindgen.
#
# The rocksdb cdylib must be linked with the NDK's static libc++ (see crates/vault-graph/build.rs).
# CXXSTDLIB=c++_static alone is not enough: rustc does not pull those archives into the .so.
set -euo pipefail
variant="${1:-both}"
vs="${2:-$(cd "$(dirname "$0")/../.." && pwd)/VaultSearch-oxigraph}"
here="$(cd "$(dirname "$0")/.." && pwd)"
jni="$here/app/src/debug/jniLibs/arm64-v8a"
unstripped="$(mktemp -d)/libvault_graph.so"
mkdir -p "$jni"
ndk_strip="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"
ndk_nm="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-nm"

build_one() {
  local name="$1" # output soname without lib/ .so
  shift
  local out
  out="$(mktemp -d)"
  (cd "$vs" && cargo ndk -t arm64-v8a -P 30 -o "$out" build --release -p vault-graph "$@")
  # uniffi-bindgen library mode reads the UNIFFI_META symbols; on the stripped copy it finds no crate
  # and writes nothing, so keep the unstripped build for binding generation.
  cp "$out/arm64-v8a/libvault_graph.so" "$unstripped"
  "$ndk_strip" --strip-unneeded "$out/arm64-v8a/libvault_graph.so"
  cp "$out/arm64-v8a/libvault_graph.so" "$jni/lib${name}.so"
  ls -l "$jni/lib${name}.so"
}

undefined_cxx() {
  local so="$1"
  # Anything not provided by libc / libm / libdl (and not a weak undefined).
  "$ndk_nm" -D --undefined-only "$so" | awk '$1=="U" {print $2}' | grep -v '@LIBC' || true
}

case "$variant" in
  mem)
    build_one vault_graph_mem
    # Also install as the default name so a mem-only APK works without a UniFFI override.
    cp "$jni/libvault_graph_mem.so" "$jni/libvault_graph.so"
    ;;
  rocksdb)
    build_one vault_graph --features rocksdb
    ;;
  both)
    build_one vault_graph_mem
    build_one vault_graph --features rocksdb
    ;;
  *)
    echo "usage: $0 [mem|rocksdb|both] [VaultSearch checkout]" >&2
    exit 2
    ;;
esac

if [[ $variant == rocksdb || $variant == both ]]; then
  cxx="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so"
  cp "$cxx" "$jni/libc++_shared.so"
  "$ndk_strip" --strip-unneeded "$jni/libc++_shared.so"
  ls -l "$jni/libc++_shared.so"
  needed="$("$ANDROID_NDK_HOME"/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf -d "$jni/libvault_graph.so" | grep NEEDED || true)"
  echo "$needed"
  if ! grep -q 'libc++_shared.so' <<<"$needed" || ! grep -q 'libc.so' <<<"$needed"; then
    echo "libvault_graph.so is missing DT_NEEDED libc++_shared.so or libc.so:" >&2
    echo "$needed" >&2
    exit 1
  fi
fi

tmp="$(mktemp -d)"
(cd "$vs" && cargo run -q -p vault-graph --bin uniffi-bindgen -- generate \
  --library "$unstripped" --language kotlin \
  --out-dir "$tmp" --config crates/vault-graph/uniffi.toml --no-format)
cp "$tmp/com/pawelkat/vaultgraph/vault_graph.kt" "$here/app/src/debug/java/com/pawelkat/vaultgraph/vault_graph.kt"
echo "jniLibs:"
ls -l "$jni"
