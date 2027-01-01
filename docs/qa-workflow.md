# Vitruvius Asset Iteration & QA Workflow (Agent Guide)

Compact reference for LLMs (Antigravity / Codex / Claude Code) iterating on procedural `.vgs` and `.lasm` assets.

## 1. Headless CLI Commands

Run via Gradle (`.\gradlew.bat workbenchCli --args="..."`) using JDK 25.

| Command | Purpose |
| --- | --- |
| `lint <file.lasm\|script.vgs> [--node name] [--overrides file] [--structural] [--strict] [--json]` | Run `AssetQaLinter` (bare/unconnected walls, iron bars, panes, fences; isolated walls; torches on railings; unpaired rails; 16M Workbench volume limit). `--structural` adds floating blocks and merge overlaps. `--strict` exits non-zero on warnings or errors. |
| `matrix <file.lasm\|script.vgs> [--config qa-matrix.json] [--out dir] [--size px] [--structural]` | Sweep parameter presets from `qa-matrix.json` and emit `report.html`, `report.md`, `report.json`, and isometric `thumb_*.png` thumbnails. |
| `validate <file.lasm\|script.vgs> [--strict] [--report out.json\|-]` | Validate graph structure (and evaluate when `--strict` or `--report` is passed). |
| `run <script.vgs> [--out out.lasm] [--eval] [--stats] [--strict]` | Compile `.vgs` → `.lasm` and optionally evaluate headlessly. |
| `eval <file.lasm> [--overrides file.json\|project.vproj] [--slice y] [--strict]` | Evaluate a `.lasm` asset with optional parameter overrides. |

Examples (`DiamondFlex`):
```powershell
.\gradlew.bat workbenchCli --args="lint highway/DiamondFlex.lasm --structural --json"
.\gradlew.bat workbenchCli --args="matrix highway/DiamondFlex.lasm --config DiamondFlex/qa-matrix.json --out tmp/qa-matrix/DiamondFlex --structural"
```

## 2. Built-in MCP Tools (`http://127.0.0.1:25595/mcp`)

| Tool | Arguments | What it does |
| --- | --- | --- |
| `reload_asset` | `{ path, placement_id?, overrides?, structural? }` | Re-evaluates a `.vgs`/`.lasm` off-thread via `LiveAssetWatcher`, runs `AssetQaLinter` (merging eval diagnostics), and returns `{ ok, elapsed_ms, blocks, lint, error? }`. |
| `qa_lint` | `{ path, overrides?, structural?: bool }` | Runs `AssetQaLinter` on a `.vgs`/`.lasm` (including evaluator `validation.*` diagnostics) and returns structured JSON diagnostics with coordinates. |
| `feedback_latest` | `{ include_image?: bool }` | Reads the latest annotated screenshot bundle from `<vitruvius config>/feedback/latest.txt`, returning `prompt`, `meta`, and optionally `annotated.png`. |
| `camera_rig` | `{ action: "list"\|"init"\|"capture"\|"diff", rig_path?, bookmark?, asset?, out_png?, before_png?, after_png?, diff_out? }` | Manages named `qa-cameras.json` bookmarks, renders headless bookmark captures, and computes before/after pixel-diff heatmaps. |
| `qa_overlays` | `{ light?, clearance?, lint?, min_clearance?, slice_enabled?, slice_axis?, slice_at? }` | Toggles live QA overlays (block-light heatmap, clearance envelope, lint markers) and interactive X/Y/Z slice clipping plane. |
| `run_matrix` | `{ asset, config_path?, out_dir?, size?, structural? }` | Runs parameter preset sweep and returns summary JSON + paths to `report.html` and `report.md`. |

Existing workbench tools (`get_graph`, `run_script`, `inspect`, `preview`, `inspect_blocks`, `document`) remain documented in `docs/inspection.md`.

## 3. Annotated Screenshot Feedback Bundle

Each capture saved from `FeedbackWindow` creates `<vitruvius config>/feedback/<timestamp>/`:

- `raw.png` — unmodified capture (for visual regression diffing)
- `annotated.png` — composited arrows, boxes, freehand strokes, and numbered pins
- `meta.json` — asset path, placement ID, camera pose (`pos`, `yaw`, `pitch`, `fov`), dimension, parameter overrides, nearby diagnostics, and pin metadata
- `prompt.md` — ready-to-paste Markdown prompt referencing `annotated.png` and pin coordinates

## 4. Per-Asset QA Files

Starter configs for `DiamondFlex`:
- `DiamondFlex/qa-cameras.json` — named bookmarks (`top_plan`, `under_bridge`, `gore_closeup`, `retaining_wall`, `pier_detail`, `night_lighting`)
- `DiamondFlex/qa-matrix.json` — parameter presets (`default_3_2_1_urban`, `compact_2_1_1`, `wide_4_2_2`, `sloped_embankment`, `layout_only_draft`)

## 5. Shared Python Asset Pipeline

Shared build, CLI, lint, stamping, and install helpers live in `tools-dev/asset_pipeline.py` and `tools-dev/verify_assets.py`. Configure local overrides with `VITRUVIUS_JAVA`, `VITRUVIUS_PROFILE_DIR`, or `VITRUVIUS_SCHEMATICS_DIR` instead of hardcoding launcher paths.
