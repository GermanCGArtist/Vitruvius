# Subnet Input Nodes

## Expose the asset controls of a subnet

**Parent sockets → subnet inputs → body Output**

Use Geometry input for an asset, Number or Integer input for Count, and Vector input for Step, then wire them to an Array in the subnet. For a placement module, pass Points to Instance or pass Curve to Instance on curve. Surface input can feed Scatter and Block state input can feed a Block generator.

**Troubleshooting.** If a Repeat body input is absent on the parent, check whether it is designated as Index. For remaining sockets, check the matching type and local defaults.

## Ports and defaults

Only available inside an **Assembly** or **Repeat** subnet (`Shift A → Assembly`). Each exposes a socket on the parent node and outputs the value passed into that socket (or its local default when unwired).

| Node | Op | Output Type | Notes |
|---|---|---|---|
| `Geometry input` | `GEOMETRY_INPUT` | `Geometry` | Also receives feedback geometry in `Repeat` loops. |
| `Number input` / `Integer input` | `NUMBER_INPUT` | `Number` | Supports `Float` / `Integer` mode. In `Repeat`, one port is designated as `Index` (`0, 1, 2...`). |
| `Vector input` | `VECTOR_INPUT` | `Vector` | Supports relative references on its default value. |
| `Surface input` | `SURFACE_INPUT` | `Surface` | Passes surface locations into a subnet. |
| `Points input` | `POINTS_INPUT` | `Points` | Passes point lists into a subnet. |
| `Block state input` | `BLOCK_STATE_INPUT` | `Block state` | Supports **Browse blocks…** and relative references. |
| `Curve input` | `CURVE_INPUT` | `Curve` | Passes curves into a subnet. |

[Related node · Assembly](assembly.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
