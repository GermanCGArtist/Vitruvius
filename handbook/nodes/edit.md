# Edit

## Paint a doorway into a blank wall

**Shape generator → Edit → Output**

Feed a stone Box sized (7, 5, 1) into Edit. Select Erase and paint a two-block-high opening from the bottom edge in the 3D preview. Switch to Replace and paint the rim with a contrasting brush block.

**Troubleshooting.** If brush strokes have no effect, check that Edit is displaying in the preview and that the tool is set to Erase or Replace.

## Ports and defaults

- **Op:** `EDIT`
- **Output:** `Geometry`

Applies interactive 3D block painting strokes (`Add`, `Replace`, `Erase`) on top of an optional input geometry.

| Socket | Type | Default | Description |
|---|---|---|---|
| `geometry` | `Geometry` | Empty | Base geometry to paint onto. |

**Parameters:**
- **Brush block**: Block state used when painting with `Add` or `Replace`.
- **Tool**: `Inspect`, `Add`, `Replace`, or `Erase`. Selecting `Add`, `Replace`, or `Erase` flags this node in the 3D preview.
- **Place at origin**: Places the brush block at `(0, 0, 0)` (useful for starting from empty geometry).
- **Connect panes, bars, fences, and walls**: Recalculates neighbor block connections on the output.

[Related node · Cut](cut.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
