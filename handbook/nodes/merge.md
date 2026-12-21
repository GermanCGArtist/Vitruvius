# Merge

## Give one material priority

**Stone box and gold block → Merge → Output**

Connect a stone box to Lower and a gold block to Upper. Make sure both occupy the origin. Swap the inputs and inspect that cell. The upper block wins.

**Troubleshooting.** If the overlay disappears, disconnect the mask and check that the inputs overlap.

## Ports and defaults

- **Op:** `MERGE`
- **Output:** `Geometry`

Combines `upper` and `lower` geometries. At occupied cells, `upper` takes priority over `lower`. Air passes through; explicit erasures (from `Edit` or `Cut`) remove blocks.

| Socket | Type | Default | Description |
|---|---|---|---|
| `upper` | `Geometry` | Empty | Priority geometry layer. |
| `lower` | `Geometry` | Empty | Base geometry layer. |
| `Upper layer mask` (`mask`) | `Geometry` | None | Optional mask. Only cells occupied in `mask` allow `upper` blocks/erasures through. |

**Parameters:**
- **Invert mask** (shown when `mask` is wired): Applies `upper` only where `mask` is empty.
- **Swap priority** (shown when both `upper` and `lower` are wired): Swaps the `upper` and `lower` connections.
- **Connect panes, bars, fences, and walls**: Recalculates neighbor block connections on the output.

[Related node · Output](output.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
