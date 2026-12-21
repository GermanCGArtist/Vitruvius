# Array

## Repeat a column

**Shape generator → Array → Output**

Set Step to (3,0,0) and Count to 5. The first copy starts at zero. The last starts at (5 − 1) × 3 = 12. Increasing Count grows the work in proportion to the number of copies.

**Troubleshooting.** If only one copy appears, inspect Step. A zero vector places every copy in the same cells.

## Ports and defaults

- **Op:** `ARRAY`
- **Output:** `Geometry`

Repeats input geometry `count` times, stepping by `step` each copy (`0, step, 2*step, ...`).

| Socket | Type | Default | Description |
|---|---|---|---|
| `geometry` | `Geometry` | Empty | Geometry to repeat. |
| `step` | `Vector` | `(0, 0, 0)` | Offset between consecutive copies. |
| `count` | `Number` | `3` | Number of copies (`0` to `1,000,000`). |

**Parameters:**
- **Count**, **XYZ** (`step`) when unwired.
- **Connect panes, bars, fences, and walls**: Recalculates neighbor block connections on the output.

[Related node](value.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
