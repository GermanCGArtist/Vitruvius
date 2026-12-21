# Curve line

## Lay out a straight diagonal guide

**Curve line → Curve to blocks → Output**

Set Start to (0, 0, 0) and End to (8, 0, 4). Flag the line to inspect its endpoints, then rasterize it with Curve to blocks to see the voxel footprint.

**Troubleshooting.** If the guide goes straight east, check whether End still has its default Z value of zero.

## Ports and defaults

- **Op:** `CURVE_LINE`
- **Output:** `Curve`

Creates a straight two-point curve from `Start` to `End`.

| Socket | Type | Default | Description |
|---|---|---|---|
| `Start` (`start`) | `Vector` | `(0, 0, 0)` | Start coordinate. |
| `End` (`end`) | `Vector` | `(16, 0, 0)` | End coordinate. |

[Related node · Curve to blocks](curve-to-blocks.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
