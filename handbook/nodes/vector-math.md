# Vector math

## Double the spacing on a diagonal

**Combine XYZ → Vector math → Array step**

Build (2, 0, 1), select Scale, and set Factor to 2. Use the result as the Step of an Array with Count 3 and a single-block asset. The last copy lands at (8, 0, 4).

**Troubleshooting.** If the spacing follows the original vector, check the operation and Factor. Scale uses Factor for the multiplier.

## Ports and defaults

- **Op:** `VECTOR_MATH`
- **Output:** `Vector`

Component-wise and geometric 3D vector operations.

| Socket | Type | Default | Description |
|---|---|---|---|
| `vector` | `Vector` | `(0, 0, 0)` | First vector (`A` / `Vector`). |
| `other` | `Vector` | `(0, 0, 0)` | Second vector (`B` / `Normal` / `Multiplier` / `Max` / `Increment` / `Incident`). |
| `third` | `Vector` | `(0, 0, 0)` | Third vector (`Addend` / `Min` / `Reference`). |
| `factor` | `Number` | `1` | Scalar factor (`Scale` / `IOR`). |

**Operations:** `Add`, `Subtract`, `Multiply`, `Divide`, `Multiply add`, `Cross product`, `Project`, `Reflect`, `Refract`, `Faceforward`, `Scale`, `Normalize`, `Absolute`, `Negate`, `Minimum`, `Maximum`, `Floor`, `Ceil`, `Round`, `Fraction`, `Modulo`, `Wrap`, `Snap`, `Sine`, `Cosine`, `Tangent`.

[Related node · Combine XYZ](combine-xyz.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
