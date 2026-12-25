#!/usr/bin/env bash
# Builds the debug-only in-memory Oxigraph library (VaultSearch crates/vault-graph, default features, no
# on-disk store) for arm64-v8a, strips it, copies it to app/src/debug/jniLibs/arm64-v8a/libvault_graph.so
# (gitignored) and regenerates the Kotlin bindings. assembleDebug / packageDebug fail if the .so is missing.
#   tools/build-vault-graph.sh [VaultSearch checkout, default ../VaultSearch-oxigraph]
# Needs: rustup target aarch64-linux-android, cargo-ndk, ANDROID_NDK_HOME.
set -euo pipefail
vs="${1:-$(cd "$(dirname "$0")/../.." && pwd)/VaultSearch-oxigraph}"
here="$(cd "$(dirname "$0")/.." && pwd)"
jni="$here/app/src/debug/jniLibs/arm64-v8a"
mkdir -p "$jni"
ndk_strip="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"

out="$(mktemp -d)"
(cd "$vs" && cargo ndk -t arm64-v8a -P 30 -o "$out" build --release -p vault-graph)
# uniffi-bindgen library mode reads the UNIFFI_META symbols; on the stripped copy it finds no crate
# and writes nothing, so keep the unstripped build for binding generation.
unstripped="$(mktemp -d)/libvault_graph.so"
cp "$out/arm64-v8a/libvault_graph.so" "$unstripped"
"$ndk_strip" --strip-unneeded "$out/arm64-v8a/libvault_graph.so"
cp "$out/arm64-v8a/libvault_graph.so" "$jni/libvault_graph.so"

tmp="$(mktemp -d)"
(cd "$vs" && cargo run -q -p vault-graph --bin uniffi-bindgen -- generate \
  --library "$unstripped" --language kotlin \
  --out-dir "$tmp" --config crates/vault-graph/uniffi.toml --no-format)
cp "$tmp/com/pawelkat/vaultgraph/vault_graph.kt" "$here/app/src/debug/java/com/pawelkat/vaultgraph/vault_graph.kt"
# Kotlin block comments nest: a rustdoc glob like `shared/*.ttl` puts `/*` inside the generated KDoc,
# which opens a nested comment and breaks compilation ("Unclosed comment"). Write such `/*` as `/&#42;`
# (renders as /* in the KDoc). Only lines inside doc comments are touched.
python3 - "$here/app/src/debug/java/com/pawelkat/vaultgraph/vault_graph.kt" <<'PY'
import re, sys
p = sys.argv[1]
s = open(p, encoding="utf-8").read()
fixed = re.sub(r"(?m)^([ \t]*\*(?!/).*?)/\*", lambda m: m.group(1) + "/&#42;", s)
open(p, "w", encoding="utf-8").write(fixed)
PY
echo "jniLibs:"
ls -l "$jni"
