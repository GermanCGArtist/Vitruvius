# Switch

## Preview two roof variants

**Two roof shapes → Switch → Output**

Keep Geometry as the Switch type. Wire a Box roof to Input 0 and a Dome roof to Input 1. Set Select input to 0 and then 1 to compare the two designs.

**Troubleshooting.** If selection produces an empty preview, check that the selected zero-based input has a connected roof.

## Ports and defaults

- **Op:** `SWITCH`
- **Output:** Configurable (`Switch type`, default `Geometry`)

Passes through one of its `1`–`16` inputs selected by `Select input` (`0` = leftmost `Input 0`). If the selected input is unwired, outputs the empty value for the chosen type (`empty geometry`, `0`, `(0,0,0)`, `minecraft:air`, or `empty curve`).

| Socket | Type | Default | Description |
|---|---|---|---|
| `Select input` (`index`) | `Number` | `0` | Zero-based index of the input to pass through (clamped to `[0, Inputs - 1]`). |
| `Input 0`..`Input N` (`in0`..`in15`) | Matches `Switch type` | Empty | Candidate inputs. |

**Parameters:**
- **Switch type**: `Geometry`, `Number`, `Vector`, `Surface`, `Points`, `Block state`, or `Curve`. Changing the type disconnects incompatible wires.
- **Inputs**: Number of input sockets (`1` to `16`, default `2`).

[Related node · Value / Integer](value.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
