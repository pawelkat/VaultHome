#!/usr/bin/env bash
# Host (x86_64 Linux) build of vault-graph for the JVM parity test (ZorgOxigraphParityTest). Use the same VaultSearch
# revision the checked-in Kotlin binding (app/src/debug/java/com/pawelkat/vaultgraph/vault_graph.kt) came from, or
# UniFFI's checksum check fails. The library is copied to ../vault-graph-host/ (the test's default; override with
# VAULT_GRAPH_HOST_LIB_DIR).
#   tools/build-vault-graph-host.sh [VaultSearch checkout, default ../VaultSearch-oxigraph]
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
repo="${1:-$(cd "$here/.." && pwd)/VaultSearch-oxigraph}"
out="$(cd "$here/.." && pwd)/vault-graph-host"
export PATH="$HOME/.cargo/bin:$PATH"
(cd "$repo" && cargo build --release -p vault-graph)
mkdir -p "$out"
cp "$repo/target/release/libvault_graph.so" "$out/"
ls -l "$out/libvault_graph.so"
