# Block state

## Share a material across generators

**Block state → Block and Shape generator**

Choose `minecraft:stone_bricks`. Wire the node to a Block's Block state and a Shape generator's Outline block. Change the shared value to inspect the material update in both previews.

**Troubleshooting.** If a solid shape still contains its previous material, inspect its separate Fill block socket.

## Ports and defaults

- **Op:** `BLOCK_STATE`
- **Output:** `Block state`

Outputs a Minecraft block state string.

**Parameters:**
- **Block state**: Block ID and optional properties (e.g. `minecraft:oak_planks`), with **Browse blocks…** picker. Supports relative references.

[Related node · Shape generator](shape.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
