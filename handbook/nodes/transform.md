# Transform

## Rotate and place an entrance stair

**Block → Transform → Output**

Choose an oak stair with `facing=east`. Set Y rotation to 90° and offset to (4, 0, 0). Check the stair at X = 4 and compare its facing with the source.

**Troubleshooting.** If a rotation reports an invalid block state, inspect the block named in the error. Try a Y-only turn for assets that require an upright orientation.

## Ports and defaults

- **Op:** `TRANSFORM`
- **Output:** `Geometry`

Rotates and translates input geometry. Rotations are applied around `(0, 0, 0)` in order **X → Y → Z** (in 90° quarter turns), and `offset` is applied last. Block states (such as stairs, logs, and beds) are rotated to match; if any block has no valid state for the requested rotation, the node reports an error identifying the block.

| Socket | Type | Default | Description |
|---|---|---|---|
| `geometry` | `Geometry` | Empty | Geometry to transform. |
| `offset` | `Vector` | `(0, 0, 0)` | Translation offset in blocks. |
| `turns` (`Y turns input`) | `Number` | `0` | Quarter turns around Y (overrides **Y rotation** picker when wired). |
| `turnsX` (`X turns input`) | `Number` | `0` | Quarter turns around X (overrides **X rotation** picker when wired). |
| `turnsZ` (`Z turns input`) | `Number` | `0` | Quarter turns around Z (overrides **Z rotation** picker when wired). |

**Parameters:**
- **X rotation**, **Y rotation**, **Z rotation**: `0°`, `90°`, `180°`, or `270°` (when the corresponding turns socket is unwired).
- **XYZ** (`offset`): Translation vector when `offset` is unwired.

[Related node · Align to side](align-to-side.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
