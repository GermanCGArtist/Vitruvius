# Output

## Publish the intended result

**Merge → Assembly Output**

Preview a single shelf row, then connect the complete array to the root geometry input. Compare the row preview with Preview output before saving.

**Troubleshooting.** If only one row is published, trace the final wire. An intermediate display flag can show a different stage.

## Ports and defaults

- **Op:** `OUTPUT`
- **Output:** *(Graph root / subnet output)*

Built-in terminal node of every graph and subnet. Cannot be deleted or copied. Its `geometry` input defines the published output of the assembly (used by **Bake**, **Link to scene**, and parent **Assembly** / **Repeat** nodes).

| Socket | Type | Default | Description |
|---|---|---|---|
| `geometry` | `Geometry` | Empty | Final geometry published by this graph or subnet. |

[Related node](merge.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
