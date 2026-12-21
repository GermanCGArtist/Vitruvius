# Vector measure

## Measure the length of a ramp guide

**Two endpoint vectors → Vector measure**

Select Distance and enter (0, 0, 0) for A and (3, 4, 0) for B. The resulting Number is 5, which can drive a downstream distance or spacing socket.

**Troubleshooting.** If B is hidden, check the operation. Length measures A alone.

## Ports and defaults

- **Op:** `VECTOR_MEASURE`
- **Output:** `Number`

Computes a scalar measurement from one or two vectors.

| Socket | Type | Default | Description |
|---|---|---|---|
| `A` (`vector`) | `Vector` | `(0, 0, 0)` | First vector. |
| `B` (`other`) | `Vector` | `(0, 0, 0)` | Second vector (hidden for `Length`). |

**Operations:** `Dot product`, `Length`, `Distance`.

[Related node · Curve line](curve-line.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
