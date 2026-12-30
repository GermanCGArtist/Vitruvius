# Route Painting, Elevation & Lake Crossings

Vitruvius **2.0.0-alpha.136** adds a reusable, Blender-style weight painting tool for procedural route assets, a central Elevation & Terrain Datum panel, world-space fallback surface height resolution, and full CloverFlex integration.

## Quick start

1. Select a linked procedural assembly (for example **CloverFlex** or **RoutePaint_Wall_Example**) in the **F6** editor.
2. Open **Properties → Assembly Parameters** and click **Route Paint** (next to **Handles**).
3. Pick a **Channel** (discovered dynamically from the HDA — no asset names are hard-coded in the brush engine), a **Route**, and a **Target Scope** (`SINGLE`, `BOTH_DIRECTIONS`, `GROUP`, or `EXPLICIT_SET`).
4. Left-click and drag along the route centerline to paint. **Each stroke is one undo operation.** Press **Escape** to cancel an active stroke or exit Route Paint.

### Controls & shortcuts

| Action | Control |
|---|---|
| Paint / Erase / Smooth / Sample / Fill Between | Tool buttons in the Route Paint HUD |
| Adjust brush radius | `[` / `]` or the **Radius (m)** slider |
| Cycle overlapping routes at a stacked crossing | **Tab** or **Cycle Crossing (Tab)** |
| Lock / Hide / Isolate / Clear Channel / Invert Mask | Buttons in the Route Paint HUD |
| Exact interval input | **Start/End (s)** + **Apply Interval** |
| Cancel stroke / Exit paint mode | **Escape** |

## Precedence rules

Every station is resolved deterministically once per route in `RouteProfileSolver`:

1. **Explicit Route Paint** (`PaintSpan`, ordered by layer, then insertion order; highest confidence wins for categorical modes with hard brush default).
2. **Legacy `SegmentOverride` baseline** (retained for backward compatibility with older `.vproj` scenes).
3. **Automatic terrain classification** (measured solid ground / water surface from `TerrainProfile`, or the separate fallback datum for unloaded terrain — never treats unloaded terrain as `Y=0`).

Erasing a painted interval reveals the underlying legacy override or automatic decision.

## Construction modes & thresholds

Available modes: `AUTO`, `AT_GRADE`, `EMBANKMENT` (hollow shell down to solid bed with stone-brick backing), `BRIDGE`, `OPEN_CUTTING`, `RETAINED_TRENCH`, `LOW_TUNNEL` (cut-and-cover), and `DEEP_TUNNEL`. Legacy `TRENCH` is retained for existing scenes and maps cleanly to `OPEN_CUTTING` (or `RETAINED_TRENCH` when explicitly migrated).

- **Engine defaults** (`AlignmentData.Thresholds`): trench `1`, low `8`, deep `16`, fill `1`, bridge `10`, minRunLength `8`.
- **CloverFlex HDA defaults**: `Tunnel_Depth = 17`, `Deep_Tunnel_Depth = 25` (inclusive: cover 16 = open, 17–24 = cut-and-cover, 25+ = deep tunnel).

## Fixing the placement surface bug (world-space fallback datum)

Older scenes stored a local `Fallback_Surface_Y` (e.g. local `42`). When an instance moved from `Y14` to `Y39` against a world surface of `Y56`, local `42` no longer matched.

Open **Properties → Elevation & Terrain Datum**:
- Check **Use World Fallback Surface Y** and enter (or migrate to) the world surface Y (e.g. `56`).
- Vitruvius resolves local fallback dynamically from the instance's actual world Y (`56 - 14 = 42`, `56 - 39 = 17`).
- Legacy scenes with **Use World Fallback Surface Y** unchecked keep their original local `Fallback_Surface_Y` unchanged until explicitly migrated.
- Moving an instance marks any previously captured `TerrainProfile` **STALE** and shows a prompt to click **Recapture Terrain** (`ClientLevel` only — never samples preview schematics).

## Elevation & lake crossings

Uncheck **Keep Legacy Vertical Profile** in **Elevation & Terrain Datum** to unlock independent lower/upper road heights, hold-elevation lengths, per-end descents (presets: **Stay +10**, **End +6**, **End 0**, **Hillside**), max grade `1:N`, grade transition length, and minimum crossing clearance. Invalid grades or clearance violations emit actionable diagnostics.

Under **Embankment / Lakebed Base**, choose `SOLID_TERRAIN_LAKEBED`, `FIXED_WORLD_Y`, or `RELATIVE_DEPTH`, plus **Extra Downward**, **Embed Depth**, **Max Depth Limit**, **Toe Width**, and **Side Slope (H:V)**. Missing bed data or hitting the max depth limit flags the span unresolved rather than silently filling lakes or leaving floating toes.

## Migration & rollback

- **UUID preservation**: Regenerated `highway/CloverFlex.lasm` preserves all **37 legacy input UUIDs** identically so existing `Muenchen Flex` `project.vproj` overrides keep working unchanged.
- **Backward compatibility**: Route paint data is stored under `__vitruvius_route_paint` inside `AssemblyNode.paramOverrides`. Older versions ignore this key cleanly.
- **Rollback**: To revert an instance to legacy behavior, clear the `__vitruvius_route_paint` override (or toggle **Keep Legacy Vertical Profile** ON and **Use World Fallback Surface Y** OFF). Never bake blocks until previews pass validation.

## Measured benchmarks

Hardware: `amd64 / Windows 11 / 32 logical cores / Java 25.0.2 / maxHeap=4096 MB`

| Scenario | Cold (ms) | Warm p50 (ms) | Warm p95 (ms) | Blocks | Regions | Excav. Volume | Heap (MB) |
|---|---:|---:|---:|---:|---:|---:|---:|
| `wall_unpainted` | 64.4 | 1.56 | 6.86 | 294 | 0 | 0 | 37 |
| `wall_painted` | 16.7 | 1.29 | 1.39 | 322 | 0 | 0 | 39 |
| `cloverflex_baseline_y14` | 3926.0 | 20.60 | 37.79 | 237,263 | 21,045 | 1,485,404 | 453 |
| `cloverflex_painted_bridge_a99nb` | 3706.8 | 21.26 | 23.21 | 253,997 | 21,045 | 1,485,404 | 1,093 |
| `cloverflex_world_y56_at_y39` | 4582.6 | 26.33 | 26.68 | 314,312 | 10,317 | 1,015,409 | 1,122 |
| `cloverflex_hillside_profile` | 3501.5 | 20.21 | 20.29 | 267,854 | 19,775 | 1,381,907 | 1,385 |

## Previews (headless renders from isolated copy)

![Wall HDA before](../../docs/route-painting/screenshots/wall_before.png)
![Wall HDA after painting moss & battlements](../../docs/route-painting/screenshots/wall_after.png)
![CloverFlex baseline](../../docs/route-painting/screenshots/cloverflex_before.png)
![CloverFlex painted bridge over dam on A99.NB](../../docs/route-painting/screenshots/cloverflex_painted_bridge.png)
![CloverFlex world surface Y56 at instance Y39](../../docs/route-painting/screenshots/cloverflex_y39_world_y56.png)
![CloverFlex asymmetric hillside profile](../../docs/route-painting/screenshots/cloverflex_hillside.png)

## Verification summary & remaining limitations

- **Verified automatically**:
  - `RouteModelAndSolverTest` (world fallback Y14/Y39 reproduction & fix, inclusive depths 16/17/24/25, precedence, erase-to-auto, anchor-relative remap/reverse/warning, non-road Python channel reuse, elevation & impossible grade).
  - `RoutePaintAcceptanceTest` (Cases 1–5, persistence/reload/rotate/mirror/isolation, merge relocation, sloping lakebed bridge-dam-bridge, all 37 CloverFlex legacy UUIDs, end-to-end painted `BRIDGE` on `A99.NB`, incremental-vs-clean `EvaluationCache` equivalence).
  - CloverFlex approved-tunnel baseline: `scene_tunnel_check.py` (headroom 53,256 / 0 bad, volume 696,500), `noses.py` (24 continuous runs), `seams.py` (0 leaks), `bore_light.py` (0 dark), `CheckJoins.java` (44,188 stairs `changed=0`; `shifted42` 44,295 stairs `changed=0`).
- **Remaining limitations / not run in this headless session**:
  - Interactive live-Minecraft GUI screenshots (ImGui brush HUD, longitudinal profile mouse dragging, live in-world gizmo overlays, and real chunk terrain recapture over a sloping Minecraft lake) require a live graphical client launch and were not executed headlessly.
  - `CloverFlex/tools-dev/depth_check.py` still checks an older pre-tunnel assumption (`CLEAR` up to Y32 at `(0, 8)` even when the road is now a full tunnel at depth 32); depths 7 and 12 pass.
  - Painted `BRIDGE` / `EMBANKMENT` transitions reuse existing CloverFlex H-supports and shell builders; full per-station partial-block portal wing-wall expansion and true chunk-sliced partial re-evaluation of the entire Python DAG remain future optimization work (warm cache hits are already 20–26 ms).
