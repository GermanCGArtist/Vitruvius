# Curve circle

## Preview a semicircular border

**Curve circle → Curve to blocks → Output**

Keep axis Y, use radius 8, and set Arc to 180°. Flag the curve to inspect the horizontal semicircle, then rasterize the arc with Curve to blocks.

**Troubleshooting.** If the arc stands vertically, check Axis. Axis Y puts the circle in the XZ plane.

## Ports and defaults

- **Op:** `CURVE_CIRCLE`
- **Output:** `Curve`

Creates a circular arc or full circle around `Center`.

| Socket | Type | Default | Description |
|---|---|---|---|
| `Center` (`center`) | `Vector` | `(0, 0, 0)` | Circle center. |
| `Radius` (`radius`) | `Number` | `8` | Circle radius (minimum `0.5`). |

**Parameters:**
- **Axis**: `X`, `Y` (default — flat on the ground), or `Z`.
- **Arc (degrees)**: Angle in `[-360, 360]` (default `360`).

[Related node · Curve to blocks](curve-to-blocks.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
