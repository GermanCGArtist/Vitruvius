# Surface

## Find placement cells above a platform

**Shape generator → Surface → Scatter → Instance**

Generate a (4, 1, 4) Box. Select axis Y and positive direction. Set Scatter count to 16 and Instance a contrasting block at the sampled positions. One block should appear above each of the 16 platform cells.

**Troubleshooting.** If markers appear underneath, check Direction. Negative values select faces in the negative axis direction.

## Ports and defaults

- **Op:** `SURFACE`
- **Output:** `Surface`

Finds all empty cells immediately adjacent to occupied blocks in `geometry` along the specified axis and direction, sorted deterministically by `(Y, Z, X)`.

| Socket | Type | Default | Description |
|---|---|---|---|
| `geometry` | `Geometry` | Empty | Source geometry. |
| `axis` | `Number` | `1` (`Y`) | Axis index (`0 = X`, `1 = Y`, `2 = Z`). |
| `direction` | `Number` | `1` | Negative (`< 0`) or positive (`>= 0`) face normal. |

[Related node · Scatter](scatter.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
