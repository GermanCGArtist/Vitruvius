# Bounds

## Measure a beam's footprint

**Shape generator → Bounds → Separate XYZ**

Create a Box with size (7, 2, 3). Select Size on Bounds. Route its Vector through Separate XYZ to use the measured width, 7, as a Number.

**Troubleshooting.** If the highest occupied coordinate seems one block below Max, remember that the maximum corner is exclusive.

## Ports and defaults

- **Op:** `BOUNDS`
- **Output:** `Vector`

Measures the axis-aligned bounding box of `geometry`.

| Socket | Type | Default | Description |
|---|---|---|---|
| `geometry` | `Geometry` | Empty | Geometry to measure. |

**Parameters:**
- **Measure**:
  - `size` (default): Bounding box dimensions `(max - min)`.
  - `min`: Minimum corner `(minX, minY, minZ)`.
  - `max`: Exclusive maximum corner `(maxX + 1, maxY + 1, maxZ + 1)`.

[Related node · Separate XYZ](separate-xyz.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
