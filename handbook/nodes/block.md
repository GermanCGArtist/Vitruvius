# Block

## Place an origin marker

**Block → Output**

Choose `minecraft:gold_block` and connect the Block to Output. The preview should show one gold block at (0, 0, 0).

**Troubleshooting.** If a bed or door places two halves, review Complete beds or Single door half in the node parameters.

## Ports and defaults

- **Op:** `BLOCK`
- **Output:** `Geometry`

Places a single block (or multi-part bed/door) at the origin `(0, 0, 0)`.

| Socket | Type | Default | Description |
|---|---|---|---|
| `Block state` (`block`) | `Block state` | `minecraft:oak_planks` | Block state to place. |

**Parameters:**
- **Block state**: Text field + **Browse blocks…** picker (when `block` is unwired).
- **Complete beds** (default `on` for new nodes): Automatically places both the head and foot of a bed, with the selected part at `(0, 0, 0)`. Disable to place a single half.
- **Single door half**: Shown when the selected block (or wired input) is a door. When off, places both upper and lower halves; enable to place only the selected half.

[Related node · Block state](block-state.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
