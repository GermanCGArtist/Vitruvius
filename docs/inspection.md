# Spatial inspection through MCP

Start with `run_script`. Evaluated block geometry gets a baseline on the first observation of a displayed node. Later edits show additions, removals, state changes, the inclusive changed box, and up to three new or changed findings. A change of document, graph level or displayed node resets the baseline. Use `detail=true` for the longer log, or `list_node_types` with `type=script` for syntax help.

Use `inspect` only when the summary leaves a question open. With no arguments it lists active findings, ten at a time. Pass `offset` to skip entries. IDs belong to the current session and remain stable while the issue kind and minimum corner match. A stale ID returns an error.

## Common requests

Each example is the argument object for one call to `inspect`.

| Goal | Arguments |
|---|---|
| Inspect a defect with an automatic camera | `{"target":"issue:12"}` |
| Compare several defects in a single PNG | `{"target":"issue:12,15,19","size":768}` |
| Check whether a change escaped a box | `{"mode":"diff","box":[0,0,0,30,9,20]}` |
| Read an X/Y cross-section | `{"mode":"profile","axis":"z","at":12}` |
| Inspect the underside of a bridge | `{"mode":"render","target":"group:Bridge/Piers","views":["bottom","iso_bottom_se"]}` |
| Show the Workbench camera | `{"target":"player"}` |
| See what changed | `{"target":"last_edit","mode":"semantic","color":"diff"}` |
| Find group names and bounds | `{"mode":"groups"}` |
| Count disconnected road components | `{"mode":"query","rule":{"check":"connectivity","group":"Roadway"}}` |

Boxes include both corners in X,Y,Z order. Y is up. A group target frames its bounding box including nearby geometry. Use the rule's `group` to restrict a check to group members. Other targets include `displayed`, `selection`, and `node:Name`. Explicit node and selection queries do not replace the displayed node's history.

`slice` defaults to a horizontal plane, `profile` to a vertical plane. Use `axis` to set the normal and `at` to override the midpoint. Each row gives the row coordinate, inclusive run and block state. Missing runs are air. Results paginate after 64 runs.

## Rules

Use `mode=query` for a single check. To save one on the current assembly level, call:

```json
{"mode":"add_rule","rule":{"check":"clearance","group":"Roadway","min":5}}
```

Save the document as a LASM to persist these settings. Use `mode=rules` to read them and `mode=clear_rules` to remove them. Both edits are undoable. Up to 16 rules run on the displayed geometry when MCP evaluates that level. They report findings and do not block placement. The VGS script format does not store them.

| Check | Meaning |
|---|---|
| connectivity | Count six-neighbour components. One passes. |
| continuity | Look for isolated barrier posts, diagonal steps and one or two missing cells along a line. |
| clearance | Require at least `min` air cells above each exposed group top, default 3. |
| intersection | Count positions shared by `group` and `other`. |
| interior | Compare the six-neighbour interior fraction with `max`, default 0.1. Uses approximate solid block classification. |
| orientation | Check explicit block state `facing` against the requested `facing`. |
| symmetry | Check occupancy mirrored about the X midpoint. |
| overlaps | Count merge collisions, including repeated writes at a position. |
| floating | Look for unsupported stairs, barriers, torches and concrete powder. |

Barrier, support and interior findings are heuristics. Intentional openings, foundations outside the assembly and unusual block models can require review. Scans group nearby findings along each axis. A repeated collision at one cell uses its last recorded source label.

## Images

Live `render` uses Minecraft's model faces and block atlas in an offscreen render target. It leaves the Workbench camera untouched. The player view uses its camera without editor overlays. Limit crops to 500,000 blocks and 1.5 million projected faces. A single image defaults to 384 pixels. Supply up to four `views` from `top`, `bottom`, `front`, `side`, `iso_se` and the other compass corners, `iso_bottom_se` and its variants, or a live orthographic angle such as `"35,20"` in yaw and pitch degrees. Pass the previous response's `image` identifier as `if_same` to omit the PNG when the bytes match.

`semantic` uses a headless rasterizer. Color modes are `material`, `groups`, `overlaps` and `diff`. Close-ups of up to 2,048 cells approximate wall arms, fences, panes, bars, stairs, slabs and torches. Use a live view for textures, corner stairs and exact model shapes. The existing `preview` also accepts an inclusive `box` crop and underside views.
