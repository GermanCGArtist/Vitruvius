# Vitruvius Asset Iteration & QA Workflow (Agent Guide)

Compact reference for LLMs (Antigravity / Codex / Claude Code) iterating on procedural `.vgs` and `.lasm` assets.

## 1. Headless CLI Commands

Run via Gradle (`./gradlew workbenchCli --args="..."`) or your existing `@tmp/cli.args` Java invocation.

| Command | Purpose |
| --- | --- |
| `lint <file.lasm\|script.vgs> [--node name] [--overrides file] [--structural] [--strict] [--json]` | Run `AssetQaLinter` (bare/unconnected walls, iron bars, panes, fences; isolated walls; torches on railings; unpaired rails; 16M Workbench volume limit). `--structural` adds floating blocks and merge overlaps. `--strict` exits non-zero on warnings or errors. |
| `validate <file.lasm\|script.vgs> [--strict] [--report out.json\|-]` | Validate graph structure (and evaluate when `--strict` or `--report` is passed). |
| `run <script.vgs> [--out out.lasm] [--eval] [--stats] [--strict]` | Compile `.vgs` → `.lasm` and optionally evaluate headlessly. |
| `eval <file.lasm> [--overrides file.json\|project.vproj] [--slice y] [--strict]` | Evaluate a `.lasm` asset with optional parameter overrides. |

Example (`DiamondFlex`):
```powershell
.\gradlew.bat workbenchCli --args="lint highway/DiamondFlex.lasm --structural --json"
```

## 2. Built-in MCP Tools (`http://127.0.0.1:25595/mcp`)

| Tool | Arguments | What it does |
| --- | --- | --- |
| `reload_asset` | `{ path, placement_id? }` | Re-evaluates a `.vgs`/`.lasm` off-thread via `LiveAssetWatcher`, runs `AssetQaLinter`, and returns `{ ok, elapsed_ms, blocks, lint, error? }`. |
| `qa_lint` | `{ path, structural?: bool }` | Runs `AssetQaLinter` on a `.vgs`/`.lasm` and returns structured JSON diagnostics with coordinates. |
| `feedback_latest` | `{ include_image?: bool }` | Reads the latest annotated screenshot bundle from `<vitruvius config>/feedback/latest.txt`, returning `prompt`, `meta`, and optionally `annotated.png`. |

Existing workbench tools (`get_graph`, `run_script`, `inspect`, `preview`, `inspect_blocks`, `document`) remain documented in `docs/inspection.md`.

## 3. Annotated Screenshot Feedback Bundle

Each capture saved from `FeedbackWindow` creates `<vitruvius config>/feedback/<timestamp>/`:

- `raw.png` — unmodified capture (for visual regression diffing)
- `annotated.png` — composited arrows, boxes, freehand strokes, and numbered pins
- `meta.json` — asset path, placement ID, camera pose (`pos`, `yaw`, `pitch`, `fov`), dimension, parameter overrides, nearby diagnostics, and pin metadata
- `prompt.md` — ready-to-paste Markdown prompt referencing `annotated.png` and pin coordinates

Recommended agent loop:
1. Call `feedback_latest` (or read the pasted `prompt.md` + `annotated.png`).
2. Edit the `.vgs` / generator stage scripts.
3. Run `qa_lint` (or CLI `lint --strict`).
4. Call `reload_asset` to refresh and verify the new block count and lint status.

## 4. Planned Next Milestones (Branch `feat/asset-iteration-qa`)

- **LiveScene placement swap:** wire `LiveAssetWatcher` directly into `LiveScene.putPlacement(...)` for zero-click in-world ghost preview updates.
- **Camera rig (`qa-cameras.json`):** named bookmarks (`top_plan`, `under_bridge`, `gore_closeup`, `retaining_wall`, `pier_detail`, `night_lighting`) with before/after pixel diffing.
- **Viewport QA overlays:** toggleable block-light heatmap, clearance envelope, lint markers, and interactive X/Y/Z clipping plane in `SolidView`.
- **Parameter matrix runner:** unified `qa-matrix.json` → HTML/Markdown report with thumbnails, 16M volume budget, overlaps, and lint counts.
