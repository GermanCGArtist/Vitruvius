# Clip

## Inspect a dome cross-section

**Shape generator → Clip → Output**

Feed in a Dome and choose Axes mode. Turn Y and Z off and set X to Keep −, leaving Relative to bounds center on. Switch X to Keep + to inspect the opposite half.

**Troubleshooting.** If the cut lands at an unexpected X coordinate, check whether Center is an offset from the bounds center or an absolute coordinate.

## Ports and defaults

- **Op:** `CLIP`
- **Output:** `Geometry`

Removes blocks and clips regions on one side of axis-aligned planes or an arbitrary plane.

| Socket | Type | Default | Description |
|---|---|---|---|
| `geometry` | `Geometry` | Empty | Geometry to clip. |
| `Center` (`center`) | `Vector` | `(0, 0, 0)` | Plane origin (or offset from bounds center). |
| `Direction` (`direction`) | `Vector` | `(0, 1, 0)` | Plane normal vector (only shown in **Plane** mode). |
| `Distance` (`distance`) | `Number` | `0` | Signed distance along `Direction` (only shown in **Plane** mode). |

**Parameters:**
- **Mode**: `Axes` or `Plane`.
- **Relative to bounds center** (default `on`): When enabled, `Center` is added to the input geometry's bounding-box center; when off, `Center` is an absolute world coordinate.
- In **Axes** mode: **X axis**, **Y axis** (default `Keep -`), **Z axis** — each set to `Off`, `Keep +`, or `Keep -`.
- In **Plane** mode: **Direction** (with `+X`, `-X`, `+Y`, `-Y`, `+Z`, `-Z` preset buttons), **Distance**, and **Keep** (`Above plane (+)` or `Below plane (-)`).
- **Connect panes, bars, fences, and walls**: Recalculates neighbor block connections on the output.

[Related node · Bounds](bounds.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
