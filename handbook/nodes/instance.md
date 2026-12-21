# Instance

## Place lamps along a path

**Curve line → Curve to points → Instance → Output**

Sample a line from (0, 0, 0) to (12, 0, 0) with spacing 4. Wire those Points to Instance and connect a lantern Block as Asset. Preview the regularly spaced lamps.

**Troubleshooting.** If the lamps appear shifted from the points, preview the asset and check its position relative to its origin.

## Ports and defaults

- **Op:** `INSTANCE`
- **Output:** `Geometry`

Places a copy of `asset` at every coordinate in `points`.

| Socket | Type | Default | Description |
|---|---|---|---|
| `asset` | `Geometry` | Empty | Geometry to instance. |
| `points` | `Points` | Empty | Target placement coordinates. |

**Parameters:**
- **Connect panes, bars, fences, and walls**: Recalculates neighbor block connections on the output.

[Related node · Curve to points](curve-to-points.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
