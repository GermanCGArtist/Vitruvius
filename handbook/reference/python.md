# Python nodes

Add a Python node from Add → Utility → Python when geometry needs a formula or per-block rule. The built-in interpreter supports a Python subset with a step limit. Scripts cannot access files or the network. The output `geo` starts as a copy of Input 1. Read `geo1` and `geo2` as inputs, use `a`, `b`, `c` for number sockets and `seed` for repeatable randomness.

## Generate a surface

```python
for x in range(32):
    for z in range(32):
        h = int(4 + 3 * noise(x, 0, z, scale=12, seed=seed) + a)
        if h > 1:
            geo.fill(x, 0, z, x, h - 2, z, "stone")
        if h > 0:
            geo.set(x, h - 1, z, "grass_block")
print(geo.count(), "blocks")
```

Apply with Ctrl + Enter. Printed output appears below the code and in preview inspection. Use `geo.fill` for uniform runs. Both endpoints are included, and reversed endpoints also fill a box, so guard empty runs.

## Geometry methods

| Method | Purpose |
|---|---|
| geo.set(x,y,z,block) / geo.get(x,y,z) | Set or read a block |
| geo.has(x,y,z) / geo.remove(x,y,z) | Test or remove a block |
| geo.fill(x1,y1,z1,x2,y2,z2,block) | Fill an inclusive box; None clears it |
| geo.clear() / geo.count() / geo.bounds() | Clear, count or inspect bounds |
| geo.blocks() / geo.positions() | List blocks or coordinates |
| geo.merge(other,dx,dy,dz) / geo.copy() / new_geo() | Combine or create geometry |
| geo.group(name) / geo.add_to_group(name,x,y,z) | Access or assign named groups |
| noise(x,y,z,scale=16,seed=0,octaves=1) | Perlin noise from 0 to 1 |
| hash(x,y,z,seed) | Repeatable position-based value |

The subset includes control flow, functions, comprehensions, f-strings, math and random. Classes, try statements and other imports are unsupported. Click the error status to jump to the failing line.

## Parallel tasks

For independent sections, put `# @parallel 16 workers=4` on the first line. Each task receives an empty `geo`, a `task_index`, `task_count` and a task-specific random seed. Outputs are overlaid in task order onto a copy of Input 1. Use the original `seed` for continuous noise at tile boundaries. Keep dependent writes in normal mode. Start with `workers=1` to compare results.

The reference describes 1–256 tasks, a shared 50 million step budget and a combined limit of one million blocks. Each task gets a share of the step budget. A failure in any task fails the evaluation.

[Source Python guide](https://github.com/GermanCGArtist/Vitruvius/blob/docs/handbook-masterplan/docs/user-guide/assembly-workbench.md#python-node) · [MCP graph scripts](mcp.md)
