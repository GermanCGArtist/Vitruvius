# Cut

## Carve a reusable opening

**Wall and doorway box → Cut → Output**

Use a wall as Geometry and a narrow, two-block-tall Box as Cutter. Position the cutter with Transform so it overlaps the wall and touches its base. Preview the opening, then move the cutter to relocate it.

**Troubleshooting.** If the wall stays solid, preview the cutter and wall in the same coordinate system and check that they overlap.

## Ports and defaults

- **Op:** `CUT`
- **Output:** `Geometry`

Erases blocks from `geometry` wherever `cutter` has blocks or Heavymatic role regions.

| Socket | Type | Default | Description |
|---|---|---|---|
| `geometry` | `Geometry` | Empty | Target geometry. |
| `cutter` | `Geometry` | Empty | Geometry whose blocks and regions define the cut volume. |

**Parameters:**
- **Connect panes, bars, fences, and walls**: Recalculates neighbor block connections on the output.

[Related node · Transform](transform.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
