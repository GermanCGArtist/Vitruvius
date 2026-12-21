# Shape generator

## Make a solid test block

**Shape generator → Output**

Choose Box, set Size to (5, 5, 5), and use stone for outline and fill. A solid result contains 125 blocks. Clearing the fill with a one-block shell removes the 27 interior cells.

**Troubleshooting.** If the center looks empty, check the fill and slice through the middle.

## Ports and defaults

- **Op:** `SHAPE`
- **Output:** `Geometry`

Generates procedural voxel shapes with configurable dimensions, shell thickness, axis, and outline/fill blocks.

| Socket | Type | Default | Description |
|---|---|---|---|
| `size` | `Vector` | `(9, 9, 9)` | Bounding box size `(X, Y, Z)`. |
| `thickness` | `Number` | `1` | Shell thickness (`1` to `ShapeSpec.MAX_SIZE`). |
| `param1` | `Number` | `3` | Shape-specific parameter 1 (see table below). |
| `param2` | `Number` | `1` | Shape-specific parameter 2 (see table below). |
| `Outline block` (`block`) | `Block state` | `minecraft:oak_planks` | Block state used for the outer shell / outline. |
| `Fill block` (`fill`) | `Block state` | `minecraft:oak_planks` | Block state used for the interior fill. Clear to empty for a hollow shape. |
| `axis` | `Number` | `1` (`Y`) | Axis index (`0 = X`, `1 = Y`, `2 = Z`) for shapes that use an orientation axis. |

**Supported Shapes (`Shape`):**

| Shape | Uses Axis | `param1` | `param2` | Description |
|---|---|---|---|---|
| `Box` | No | — | — | Solid cuboid of `sizeX × sizeY × sizeZ`. |
| `Plane` | Yes | — | — | 1-block-thick box; `axis` is the normal (`Y` = floor). Size along `axis` is always `1`. |
| `Frame` | No | — | — | Only the 12 edges of the box, with edge width = `thickness`. |
| `Ellipsoid` | No | — | — | Ellipsoid fitting the box (equal sizes = sphere). |
| `Dome` | Yes | — | — | Upper half of an ellipsoid along `+axis`; size along `axis` is the dome height. |
| `Cylinder` | Yes | — | — | Elliptic cross-section filling the box along `axis`. |
| `Cone` | Yes | `Top diameter` | — | Elliptic base at the low end of `axis` tapering to `Top diameter` (`0` = sharp tip). |
| `Pyramid` | Yes | `Top size` | — | Rectangular base at the low end of `axis` tapering to `Top size` (`0` = point). |
| `Torus` | Yes | `Tube diameter` | — | Ring lying in the plane normal to `axis`, outer size = box. |
| `Arch` | Yes | `Arch width` | — | Upper half of a torus standing on `axis` (depth direction); `Arch width` is the ring width in blocks. |
| `Tube` | Yes | `Wall width` | — | Open-ended cylinder along `axis` with a hollow core (`Wall width` thick). |
| `Grid` | Yes | `Spacing` | `Line width` | Lattice of lines (`1`-thick layer if `sizeAxis == 1`, otherwise a 3D lattice along all three axes). |

[Related node · Array](array.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
