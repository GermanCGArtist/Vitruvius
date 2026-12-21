# Separate XYZ

## Read the width and height independently

**Shape generator → Bounds → Separate XYZ**

Measure a (6, 4, 2) Box with Bounds in Size mode. Use Separate XYZ to take X = 6 for a horizontal pitch calculation and Y = 4 for a height calculation.

**Troubleshooting.** If the outputs contain corner coordinates, set Bounds to Size.

## Ports and defaults

- **Op:** `SEPARATE_XYZ`
- **Outputs:** `Number` (`X`), `Number` (`Y`), `Number` (`Z`)

Splits a vector into three independently wireable `Number` outputs (`X`, `Y`, `Z`).

| Socket | Type | Default | Description |
|---|---|---|---|
| `vector` | `Vector` | `(0, 0, 0)` | Vector to split. |

[Related node · Bounds](bounds.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
