# Instance on curve

## Orient benches along a walkway

**Curve circle and bench asset → Instance on curve → Output**

Build a short bench along local +X and feed it into Asset. Use a horizontal arc for Curve, set Spacing to 4 and Start offset to 2, and preview with Align to curve on.

**Troubleshooting.** If the benches turn sideways, compare the asset's length axis with local +X. Alignment follows the tangent in Y-axis quarter turns.

## Ports and defaults

- **Op:** `CURVE_INSTANCE`
- **Output:** `Geometry`

Places copies of `Asset` along `Curve` at regular intervals.

| Socket | Type | Default | Description |
|---|---|---|---|
| `Asset` (`asset`) | `Geometry` | Empty | Geometry to place at each sample. |
| `Curve` (`curve`) | `Curve` | Empty | Path to follow. |
| `Spacing` (`spacing`) | `Number` | `2` | Distance between copies (minimum `0.25`). |
| `Start offset` (`along`) | `Number` | `0` | Distance along the curve before the first copy. |

**Parameters:**
- **Align to curve** (default `on`): Rotates each copy in 90° quarter turns around Y so the asset's `+X` axis follows the curve tangent.
- **Connect panes, bars, fences, and walls**: Recalculates neighbor block connections on the output.

[Related node · Curve circle](curve-circle.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
