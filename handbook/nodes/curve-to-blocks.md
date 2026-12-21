# Curve to blocks

## Build a continuous outline

**Curve circle → Curve to blocks → Output**

Choose a horizontal full circle with radius 8. Select stone bricks on Curve to blocks and connect Output. Compare the block outline with the flagged green curve guide.

**Troubleshooting.** If the guide shows but the outline is missing from the final assembly, check that Output receives Geometry from Curve to blocks.

## Ports and defaults

- **Op:** `CURVE_BLOCKS`
- **Output:** `Geometry`

Voxelizes a `Curve` by filling every block the curve passes through.

| Socket | Type | Default | Description |
|---|---|---|---|
| `curve` | `Curve` | Empty | Curve to rasterize. |
| `Block state` (`block`) | `Block state` | `minecraft:stone_bricks` | Block state to place along the curve. |

**Parameters:**
- **Connect panes, bars, fences, and walls**: Recalculates neighbor block connections on the output.

[Related node · Curve circle](curve-circle.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
