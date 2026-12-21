# Random value

## Vary post heights reproducibly

**Repeat Index → Random value → Combine XYZ → Shape generator**

In a Repeat body, wire Index to Seed. Set Min to 2, Max to 5, and enable Whole numbers. Use the result as Y in Combine XYZ with X and Z set to 1, then wire Size to a Box and place each post at an index-derived X offset.

**Troubleshooting.** If every iteration uses the same seed, check that the Index wire reaches Seed. Individual heights can still repeat with different seeds.

## Ports and defaults

- **Op:** `RANDOM`
- **Output:** `Number`

Deterministic pseudo-random number generator (`SplittableRandom`) between `Min` and `Max` for a given `Seed`.

| Socket | Type | Default | Description |
|---|---|---|---|
| `Min` (`min`) | `Number` | `0` | Lower bound. |
| `Max` (`max`) | `Number` | `1` | Upper bound. |
| `Seed` (`seed`) | `Number` | `0` | Seed value. Wire a `Repeat` body's `Index` here for per-iteration randomness. |

**Parameters:**
- **Whole numbers**: When enabled, outputs a whole integer in `[ceil(min), floor(max)]` (both ends included).

[Related node · Repeat](repeat.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
