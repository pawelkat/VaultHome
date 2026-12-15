#!/usr/bin/env bash
# Copies the Zorg ontology files the Devices view needs from a pinned vault-ontology commit into
# app/src/main/assets/ontology/ and records the commit in app/src/main/assets/ontology/PINNED.
#   tools/sync-ontology.sh [vault-ontology checkout, default ../vault-ontology] [commit, default the PINNED one]
# The files are read with "git show <commit>:<path>", so the checkout's working tree and branch do not matter.
# The vault's Ontology/ copies are not read or written here.
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
repo="${1:-$(cd "$here/.." && pwd)/vault-ontology}"
dest="$here/app/src/main/assets/ontology"
commit="${2:-$(head -n1 "$dest/PINNED" 2>/dev/null || true)}"
[ -n "$commit" ] || { echo "no commit given and no $dest/PINNED" >&2; exit 2; }
files=(
  ontology/core.ttl
  ontology/zorg.ttl
  instances/devices.ttl
  instances/workers.ttl
  instances/software.ttl
  instances/sync.ttl
  instances/zorg.ttl
  instances/zorg-agents.ttl
  instances/zorg-controlpaths.ttl
  instances/models.ttl
)
full="$(git -C "$repo" rev-parse --verify "$commit^{commit}")"
mkdir -p "$dest/ontology" "$dest/instances"
for f in "${files[@]}"; do
  git -C "$repo" show "$full:$f" > "$dest/$f"
done
printf '%s\n' "$full" > "$dest/PINNED"
echo "pinned vault-ontology $full"
( cd "$dest" && wc -c "${files[@]}" )
