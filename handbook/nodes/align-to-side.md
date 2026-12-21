# Align to side

## Center a cap on a post

**Cap and post → Align to side → Merge → Output**

Connect a (3, 1, 3) Box to Asset and a (1, 5, 1) post to Support. Choose Top (+Y). Merge the aligned cap with the original post to preview the whole column.

**Troubleshooting.** If only the cap appears, trace the support wire into Merge. Align to side outputs the moved asset.

## Ports and defaults

- **Op:** `ALIGN_TOP`
- **Output:** `Geometry`

Moves `asset` so it sits flush against a chosen outside face of `support`, centered along the other two axes. Outputs only the moved `asset` (use **Merge** to combine it with `support`).

| Socket | Type | Default | Description |
|---|---|---|---|
| `asset` | `Geometry` | Empty | Geometry to move. |
| `support` | `Geometry` | Empty | Reference geometry whose bounding box `asset` aligns against. |

**Parameters:**
- **Side**: `Top (+Y)` (default), `Bottom (-Y)`, `East (+X)`, `West (-X)`, `South (+Z)`, `North (-Z)`.

[Related node · Merge](merge.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
