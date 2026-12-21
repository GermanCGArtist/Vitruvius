# Curve to points

## Mark equally spaced stations

**Curve line → Curve to points → Instance**

Set up an X-axis line from 0 to 12. Use Spacing 4 and Start offset 1. Instance a marker block at the points and check for markers at X = 1, 5, and 9.

**Troubleshooting.** If small spacing yields fewer coordinates than expected, neighboring samples may round to the same block coordinate and be deduplicated.

## Ports and defaults

- **Op:** `CURVE_POINTS`
- **Output:** `Points`

Resamples a `Curve` into deduplicated block coordinates (`Points`) for **Instance**.

| Socket | Type | Default | Description |
|---|---|---|---|
| `Curve` (`curve`) | `Curve` | Empty | Curve to sample. |
| `Spacing` (`spacing`) | `Number` | `2` | Sample spacing (minimum `0.25`). |
| `Start offset` (`along`) | `Number` | `0` | Starting distance along the curve. |

[Related node · Instance](instance.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
