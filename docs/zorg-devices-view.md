# Zorg Devices view

The Devices page lists every **zorg:ZorgMember** from the vault-ontology Zorg slice, not the entries of `devices.json`.

## Ontology assets

- `app/src/main/assets/ontology/` holds `ontology/core.ttl`, `ontology/zorg.ttl` and `instances/{devices,workers,software,sync,zorg}.ttl`
  copied from github.com/pawelkat/vault-ontology at the commit in `PINNED`.
- Update: `tools/sync-ontology.sh ../vault-ontology <commit>` (reads the files with `git show`, rewrites `PINNED`).
- A vault `Ontology/` copy with the same file name replaces the bundled file only if it is Zorg-aware (contains the
  `vault-ontology/zorg#` namespace). Older vault copies are skipped so they cannot drop the Zorg types. The app never
  writes the vault's `Ontology/` folder.

## Queries and engines

`zorg/ZorgQueries.kt` has four SELECTs (member facts over `?m a/rdfs:subClassOf* zorg:ZorgMember`, class axes,
hosted services and workers via `vault:hostedOn`, power chain via `zorg:controls` / `zorg:poweredVia` → board →
`zorg:bridgedBy` → bridge host). Each has the SPARQL text and the same query written in Kotlin.

| Build | Engine | APK size impact |
|---|---|---|
| debug | Oxigraph in memory (vault-graph .so, already in debug builds); falls back to the Kotlin evaluator if the library fails to load | none beyond the assets |
| release | Kotlin evaluator over the app's Turtle parser (`src/release/.../zorg/ZorgEngines.kt`) | none beyond the assets |

Release builds do not ship Oxigraph: that would add the ~4.9 MB arm64 vault-graph library plus JNA to an APK nobody
installs today. The Kotlin evaluator gives the same rows: `testDebug/.../ZorgOxigraphParityTest` runs every query on
both engines over the bundled graph (needs `tools/build-vault-graph-host.sh`; skipped without the host library).
The bundled TTL files add about 137 KB uncompressed to both builds.

## Page

- Sections by the member's first role: Routers, Hub, Worker hosts, zMonitor hosts, Bridges, Edge devices, Clients,
  Peers; Candidates (e.g. the Latitude) and Retired members get their own sections. Every role shows on the card.
- Each card: nature class, roles, `zorg:assimilationStatus` / `zorg:assimilatedOn`, capabilities, caps health and
  software lines (unchanged), hosted services and workers, bridge, and for powered devices the chain
  TowerX → towerx-power-controller → TowerX power board (`devices/towerx-power`) → note4c-bridge on note4c.
- Liveliness: the event sync watches `devices/*` plus every `zorg:livelinessKey` (`ZorgLiveliness`) next to the
  presence and worker wildcards. A card is online by its liveliness key, else its presence, else `/health`.
- Power buttons come from the chain: calls go to `<board livelinessKey>/call/<tool>` (`PowerControl`) and are
  refused while that token is not alive. Nothing is TowerX-specific any more.
- **New in Zorg**: presence ids, liveliness keys (`devices/<id>`), worker tokens and caps ids that no member
  explains, plus `devices.json` entries whose id is no member.

## devices.json

Still read and seeded as before (schema v1, backward compatible). It now only overrides display: `name`, order
(array order within a section), `hidden: true` (new, optional), and the power rules (`cooldown_s`, `confirm`,
`force_off_hold_s`, `actions`) for a member with a power chain. Its power `key` / `controller` are ignored when the
graph has a chain.

## Type tabs

The Devices page starts with **All**, followed by a scrollable Material 3 tab for each device type present, with counts.
Types come from the ontology nature (phones, computers, watches, e-readers, cameras, embedded devices). Members without a
nature fall back to their devices.json kind and then to a router/hub, worker-host or bridge role; anything else is
**Other**. "New in Zorg" entries are classified the same way. Each device appears in exactly one type tab. **All** keeps
the role sections. The selected tab survives leaving and returning to the page.

Cards combine their metadata into fewer lines. **Show details** reveals the existing detail sections; problem sections,
power status and power buttons remain visible while the card is compact.
