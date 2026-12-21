# Component

## Read just the depth of a platform

**Shape generator → Bounds → Component**

Measure a (7, 2, 5) Box with Bounds in Size mode. Connect the vector to Component and set Axis to 2. The resulting depth is 5 blocks.

**Troubleshooting.** If the result is 2, check Axis. Its default selects Y, which reads the platform thickness.

## Ports and defaults

- **Op:** `COMPONENT`
- **Output:** `Number`

Extracts a single component (`0 = X`, `1 = Y`, `2 = Z`) from a vector.

| Socket | Type | Default | Description |
|---|---|---|---|
| `vector` | `Vector` | `(0, 0, 0)` | Input vector. |
| `axis` | `Number` | `1` (`Y`) | Axis index (`0 = X`, `1 = Y`, `2 = Z`). |

[Related node · Bounds](bounds.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
