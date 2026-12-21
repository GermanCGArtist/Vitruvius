# Combine XYZ

## Drive a horizontal offset with one number

**Integer → Combine XYZ → Transform**

Wire an Integer set to 6 into X, leave Y and Z at 0, and connect the vector to Transform's Offset. A block at the origin moves to (6, 0, 0).

**Troubleshooting.** If the block moves vertically, check that the Integer goes into X and that Offset receives the vector.

## Ports and defaults

- **Op:** `VECTOR`
- **Output:** `Vector`

Builds a `Vector` from three `Number` inputs.

| Socket | Type | Default | Description |
|---|---|---|---|
| `x` | `Number` | `0` | X component. |
| `y` | `Number` | `0` | Y component. |
| `z` | `Number` | `0` | Z component. |

[Related node · Transform](transform.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
