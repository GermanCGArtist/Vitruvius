# Math

## Compute a count with clearance

**Integer → Math → Array count**

Choose Multiply add. Feed a row count of 3 into A, set B to 2 for two posts per row, and set C to 1 for an extra end post. The Array receives a count of 7.

**Troubleshooting.** If the result stops at 1, check whether Clamp (0..1) is enabled.

## Ports and defaults

- **Op:** `MATH`
- **Output:** `Number`

Full Blender-compatible floating-point scalar math node with 43 operations across 5 categories.

| Socket | Type | Default | Description |
|---|---|---|---|
| `a` | `Number` | `0` | First operand (label varies by operation, e.g. `Value`, `A`). |
| `b` | `Number` | `1` (or `0` on `Math` init) | Second operand (shown for 2- and 3-input operations). |
| `c` | `Number` | `1` | Third operand (shown for 3-input operations). |

**Parameters:**
- **Operation**: Grouped into:
  - **Functions**: `Add`, `Subtract`, `Multiply`, `Divide`, `Multiply add` (`a * b + c`), `Power`, `Logarithm` (`log_b(a)`), `Square root`, `Inverse sqrt`, `Absolute`, `Exponent` (`e^a`), `Negate`.
  - **Comparison**: `Minimum`, `Maximum`, `Less than`, `Greater than`, `Sign`, `Compare` (`|a - b| <= |c|`), `Smooth min`, `Smooth max`, `Clamp`, `Equal` (`|a - b| <= 1e-9`).
  - **Rounding**: `Round`, `Floor`, `Ceil`, `Trunc`, `Fract`, `Modulo`, `Floored modulo`, `Floor divide`, `Wrap`, `Snap`, `Pingpong`. (Rounding ops also show a quick-switch bar in Parameters.)
  - **Trigonometric** (radians): `Sine`, `Cosine`, `Tangent`, `Arcsine`, `Arccosine`, `Arctangent`, `Arctan2`, `Sinh`, `Cosh`, `Tanh`.
  - **Conversion**: `Radians` (degrees → radians), `Degrees` (radians → degrees).
- **Clamp (0..1)**: Clamps the final output to `[0, 1]`.

[Related node · Add / Subtract / Multiply / Divide](arithmetic.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
