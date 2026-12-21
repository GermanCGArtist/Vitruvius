# Repeat

## Build a progressively taller row

**Repeat Index → height and position → Repeat → Output**

Inside Repeat, add 1 to Index for a column's height and multiply Index by 3 for its X offset. Use Combine XYZ to form Size and Offset. Wire the transformed column to the body Output. With Count 4 and feedback off, preview four columns of heights 1 through 4.

**Troubleshooting.** If only the last column appears, check Feed back each iteration and confirm that the body reads Index when computing the X offset.

## Ports and defaults

- **Op:** `REPEAT`
- **Output:** `Geometry`

Runs its body sub-graph `Count` times (`0` to `4096`). Press **Tab** to edit the loop body.

| Socket | Type | Default | Description |
|---|---|---|---|
| `Count` (`count`) | `Number` | `3` | Number of iterations (`0`–`4096`). |
| *(Body inputs)* | *(varies)* | *(varies)* | All subnet input nodes inside the body except the loop `Index` port appear as sockets on the `Repeat` node. |

**Parameters:**
- **Iterations**: Default count when `count` is unwired.
- **Feed back each iteration**:
  - **Off** (default): Merges all iterations' outputs together, with later iterations on top.
  - **On**: Passes each iteration's result into the body's first `Geometry input` and outputs only the final iteration (or the initial input unchanged when `Count` is `0`).

[Related node · Subnet Input Nodes](subnet-input-nodes.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
