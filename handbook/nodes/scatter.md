# Scatter

## Sample decoration positions on a roof

**Roof → Surface → Scatter → Instance**

Feed a (5, 1, 5) roof into a Y-positive Surface. Set Scatter count to 5 and seed to 12, then Instance a light at each point. Reusing the seed and unchanged roof reproduces the placement.

**Troubleshooting.** If you get fewer lights than requested, check how many exposed cells Surface supplies. Scatter samples distinct cells up to the available count.

## Ports and defaults

- **Op:** `SCATTER`
- **Output:** `Points`

Randomly selects up to `count` distinct positions from a `Surface` using `seed`.

| Socket | Type | Default | Description |
|---|---|---|---|
| `surface` | `Surface` | — | Surface locations to sample from. |
| `count` | `Number` | `3` | Number of points to pick. |
| `seed` | `Number` | `0` | Random seed. |

[Related node · Surface](surface.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
