# Assembly Workbench Node Reference

This guide covers nodes available in alpha.84 of Vitruvius's **Assembly Workbench** (`Shift A` menu, graph evaluator, and `.lasm` assemblies). For newer features, see the [Python node](../user-guide/assembly-workbench.md#python-node). For an interactive walkthrough and graph shortcuts, see the [Assembly Workbench user guide](../user-guide/assembly-workbench.md).

## Overview

- **Flow:** Nodes evaluate top-to-bottom. Input sockets sit along the top edge of a node, and output sockets sit along the bottom edge.
- **Socket & wire types:**
  - **Geometry** (teal): Voxel blocks, block-entity data, Heavymatic role volumes/regions, and optional curve guides.
  - **Number** (grey): Double-precision floating-point values (or whole integers when **Integer** mode is enabled). Rounds to whole blocks at voxel and count inputs.
  - **Vector** (blue): 3D `(X, Y, Z)` double-precision vector.
  - **Surface** (yellow): Sorted list of exposed face positions adjacent to geometry along a chosen axis/direction.
  - **Points** (pink): Ordered or shuffled list of 3D block coordinates (`Vec3i`).
  - **Block state**: Minecraft block state string (e.g., `minecraft:oak_planks` or `minecraft:cobblestone_stairs[facing=east,half=top]`).
  - **Curve**: Polyline or Catmull-Rom spline in 3D space.
- **Driving & exposing parameters:** Unwired Number, Vector, and Block state inputs show a **Drive** button to create a connected input node with the current default. Inside an Assembly or Repeat subnet, free inputs show **Expose** to promote them as sockets on the parent node.
- **References & expressions:** Number, Vector, and Block state parameters support Houdini-style relative references (`ch("../Rows/count")`) and math expressions (`ch("Rows/count") * 2 + 1`). A wire on the same socket overrides a reference.
- **Evaluation budget:** Graphs share an evaluation budget (`1,000,000` operations/cells). Loops (`Repeat`) are capped at `4096` iterations.

---

## Node Index

| Category | Nodes |
|---|---|
| [Generate](#generate) | [Block](#block), [Shape generator](#shape-generator) |
| [Input](#input) | [Value / Integer](#value--integer), [Block state](#block-state) |
| [Geometry](#geometry) | [Edit](#edit), [Transform](#transform), [Array](#array), [Align to side](#align-to-side), [Merge](#merge), [Cut](#cut), [Clip](#clip), [Instance](#instance) |
| [Measure](#measure) | [Bounds](#bounds) |
| [Math](#math) | [Math](#math-1), [Add](#add), [Subtract](#subtract), [Multiply](#multiply), [Divide](#divide), [Random value](#random-value) |
| [Vector](#vector) | [Vector math](#vector-math), [Vector measure](#vector-measure), [Separate XYZ](#separate-xyz), [Combine XYZ](#combine-xyz), [Component](#component) |
| [Points](#points) | [Surface](#surface), [Scatter](#scatter) |
| [Curve](#curve) | [Curve](#curve-1), [Curve line](#curve-line), [Curve circle](#curve-circle), [Instance on curve](#instance-on-curve), [Curve to points](#curve-to-points), [Curve to blocks](#curve-to-blocks) |
| [Interaction / Handles](#interaction-guides-and-validation) | Axis, Position, Rotation, Scale, Radius, Curve, Toggle, Direction, Choice and Connection Handle, Merge Handles, Transform Handles, Handle Switch, Handle Output |
| [Guides](#interaction-guides-and-validation) | One node per guide kind |
| [Validation](#interaction-guides-and-validation) | Validate Curve, Segment Length, Orthogonal, Detect Overlap and others, Report Warning, Report Error, Merge Diagnostics, Validation Gate |
| [Utility](#utility) | [Switch](#switch) |
| [Assembly & Subnets](#assembly--subnets) | [Assembly](#assembly), [Repeat](#repeat), [Subnet Input Nodes](#subnet-input-nodes), [Source](#source), [Output](#output) |

---

## Generate

### Block

- **Op:** `BLOCK`
- **Output:** `Geometry`

Places a single block (or multi-part bed/door) at the origin `(0, 0, 0)`.

| Socket | Type | Default | Description |
|---|---|---|---|
| `Block state` (`block`) | `Block state` | `minecraft:oak_planks` | Block state to place. |

**Parameters:**
- **Block state**: Text field + **Browse blocks…** picker (when `block` is unwired).
- **Complete beds** (default `on` for new nodes): Automatically places both the head and foot of a bed, with the selected part at `(0, 0, 0)`. Disable to place a single half.
- **Single door half**: Shown when the selected block (or wired input) is a door. When off, places both upper and lower halves; enable to place only the selected half.

---

### Shape generator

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

---

## Input

### Value / Integer

- **Op:** `NUMBER`
- **Output:** `Number`

Outputs a constant or referenced number. Available in `Shift A → Input` as **Value** (Float) or **Integer**.

**Parameters:**
- **Type**: `Float` or `Integer`. Integer mode rounds to whole numbers and displays an integer field.
- **Value**: Numeric value (default `1`). Supports relative references and expressions.

---

### Block state

- **Op:** `BLOCK_STATE`
- **Output:** `Block state`

Outputs a Minecraft block state string.

**Parameters:**
- **Block state**: Block ID and optional properties (e.g. `minecraft:oak_planks`), with **Browse blocks…** picker. Supports relative references.

---

## Geometry

### Edit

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

---

### Transform

- **Op:** `TRANSFORM`
- **Output:** `Geometry`

Rotates and translates input geometry. Rotations are applied around `(0, 0, 0)` in order **X → Y → Z** (in 90° quarter turns), and `offset` is applied last. Block states (such as stairs, logs, and beds) are rotated to match; if any block has no valid state for the requested rotation, the node reports an error identifying the block.

| Socket | Type | Default | Description |
|---|---|---|---|
| `geometry` | `Geometry` | Empty | Geometry to transform. |
| `offset` | `Vector` | `(0, 0, 0)` | Translation offset in blocks. |
| `turns` (`Y turns input`) | `Number` | `0` | Quarter turns around Y (overrides **Y rotation** picker when wired). |
| `turnsX` (`X turns input`) | `Number` | `0` | Quarter turns around X (overrides **X rotation** picker when wired). |
| `turnsZ` (`Z turns input`) | `Number` | `0` | Quarter turns around Z (overrides **Z rotation** picker when wired). |

**Parameters:**
- **X rotation**, **Y rotation**, **Z rotation**: `0°`, `90°`, `180°`, or `270°` (when the corresponding turns socket is unwired).
- **XYZ** (`offset`): Translation vector when `offset` is unwired.

---

### Array

- **Op:** `ARRAY`
- **Output:** `Geometry`

Repeats input geometry `count` times, stepping by `step` each copy (`0, step, 2*step, ...`).

| Socket | Type | Default | Description |
|---|---|---|---|
| `geometry` | `Geometry` | Empty | Geometry to repeat. |
| `step` | `Vector` | `(0, 0, 0)` | Offset between consecutive copies. |
| `count` | `Number` | `3` | Number of copies (`0` to `1,000,000`). |

**Parameters:**
- **Count**, **XYZ** (`step`) when unwired.
- **Connect panes, bars, fences, and walls**: Recalculates neighbor block connections on the output.

---

### Align to side

- **Op:** `ALIGN_TOP`
- **Output:** `Geometry`

Moves `asset` so it sits flush against a chosen outside face of `support`, centered along the other two axes. Outputs only the moved `asset` (use **Merge** to combine it with `support`).

| Socket | Type | Default | Description |
|---|---|---|---|
| `asset` | `Geometry` | Empty | Geometry to move. |
| `support` | `Geometry` | Empty | Reference geometry whose bounding box `asset` aligns against. |

**Parameters:**
- **Side**: `Top (+Y)` (default), `Bottom (-Y)`, `East (+X)`, `West (-X)`, `South (+Z)`, `North (-Z)`.

---

### Merge

- **Op:** `MERGE`
- **Output:** `Geometry`

Combines `upper` and `lower` geometries. At occupied cells, `upper` takes priority over `lower`. Air passes through; explicit erasures (from `Edit` or `Cut`) remove blocks.

| Socket | Type | Default | Description |
|---|---|---|---|
| `upper` | `Geometry` | Empty | Priority geometry layer. |
| `lower` | `Geometry` | Empty | Base geometry layer. |
| `Upper layer mask` (`mask`) | `Geometry` | None | Optional mask. Only cells occupied in `mask` allow `upper` blocks/erasures through. |

**Parameters:**
- **Invert mask** (shown when `mask` is wired): Applies `upper` only where `mask` is empty.
- **Swap priority** (shown when both `upper` and `lower` are wired): Swaps the `upper` and `lower` connections.
- **Connect panes, bars, fences, and walls**: Recalculates neighbor block connections on the output.

---

### Cut

- **Op:** `CUT`
- **Output:** `Geometry`

Erases blocks from `geometry` wherever `cutter` has blocks or Heavymatic role regions.

| Socket | Type | Default | Description |
|---|---|---|---|
| `geometry` | `Geometry` | Empty | Target geometry. |
| `cutter` | `Geometry` | Empty | Geometry whose blocks and regions define the cut volume. |

**Parameters:**
- **Connect panes, bars, fences, and walls**: Recalculates neighbor block connections on the output.

---

### Clip

- **Op:** `CLIP`
- **Output:** `Geometry`

Removes blocks and clips regions on one side of axis-aligned planes or an arbitrary plane.

| Socket | Type | Default | Description |
|---|---|---|---|
| `geometry` | `Geometry` | Empty | Geometry to clip. |
| `Center` (`center`) | `Vector` | `(0, 0, 0)` | Plane origin (or offset from bounds center). |
| `Direction` (`direction`) | `Vector` | `(0, 1, 0)` | Plane normal vector (only shown in **Plane** mode). |
| `Distance` (`distance`) | `Number` | `0` | Signed distance along `Direction` (only shown in **Plane** mode). |

**Parameters:**
- **Mode**: `Axes` or `Plane`.
- **Relative to bounds center** (default `on`): When enabled, `Center` is added to the input geometry's bounding-box center; when off, `Center` is an absolute world coordinate.
- In **Axes** mode: **X axis**, **Y axis** (default `Keep -`), **Z axis** — each set to `Off`, `Keep +`, or `Keep -`.
- In **Plane** mode: **Direction** (with `+X`, `-X`, `+Y`, `-Y`, `+Z`, `-Z` preset buttons), **Distance**, and **Keep** (`Above plane (+)` or `Below plane (-)`).
- **Connect panes, bars, fences, and walls**: Recalculates neighbor block connections on the output.

---

### Instance

- **Op:** `INSTANCE`
- **Output:** `Geometry`

Places a copy of `asset` at every coordinate in `points`.

| Socket | Type | Default | Description |
|---|---|---|---|
| `asset` | `Geometry` | Empty | Geometry to instance. |
| `points` | `Points` | Empty | Target placement coordinates. |

**Parameters:**
- **Connect panes, bars, fences, and walls**: Recalculates neighbor block connections on the output.

---

## Measure

### Bounds

- **Op:** `BOUNDS`
- **Output:** `Vector`

Measures the axis-aligned bounding box of `geometry`.

| Socket | Type | Default | Description |
|---|---|---|---|
| `geometry` | `Geometry` | Empty | Geometry to measure. |

**Parameters:**
- **Measure**:
  - `size` (default): Bounding box dimensions `(max - min)`.
  - `min`: Minimum corner `(minX, minY, minZ)`.
  - `max`: Exclusive maximum corner `(maxX + 1, maxY + 1, maxZ + 1)`.

---

## Math

### Math

- **Op:** `MATH`
- **Output:** `Number`

Full Blender-compatible floating-point scalar math node with 43 operations across 5 categories.

| Socket | Type | Default | Description |
|---|---|---|---|
| `a` | `Number` | `0` | First operand (label varies by operation, e.g. `Value`, `A`). |
| `b` | `Number` | `1` (or `0` on `Math` init) | Second operand (shown for 2- and 3-input operations). |
| `c` | `Number` | `1` | Third operand (shown for 3-input operations). |

**Parameters:**
- **Operation**: Grouped into:
  - **Functions**: `Add`, `Subtract`, `Multiply`, `Divide`, `Multiply add` (`a * b + c`), `Power`, `Logarithm` (`log_b(a)`), `Square root`, `Inverse sqrt`, `Absolute`, `Exponent` (`e^a`), `Negate`.
  - **Comparison**: `Minimum`, `Maximum`, `Less than`, `Greater than`, `Sign`, `Compare` (`|a - b| <= |c|`), `Smooth min`, `Smooth max`, `Clamp`, `Equal` (`|a - b| <= 1e-9`).
  - **Rounding**: `Round`, `Floor`, `Ceil`, `Trunc`, `Fract`, `Modulo`, `Floored modulo`, `Floor divide`, `Wrap`, `Snap`, `Pingpong`. (Rounding ops also show a quick-switch bar in Parameters.)
  - **Trigonometric** (radians): `Sine`, `Cosine`, `Tangent`, `Arcsine`, `Arccosine`, `Arctangent`, `Arctan2`, `Sinh`, `Cosh`, `Tanh`.
  - **Conversion**: `Radians` (degrees → radians), `Degrees` (radians → degrees).
- **Clamp (0..1)**: Clamps the final output to `[0, 1]`.

---

### Add / Subtract / Multiply / Divide

- **Ops:** `ADD`, `SUBTRACT`, `MULTIPLY`, `DIVIDE`
- **Output:** `Number`

Shorthand two-input arithmetic nodes (`a + b`, `a - b`, `a * b`, `a / b`). `Divide` reports a socket error on `b` if `b == 0`.

| Socket | Type | Default | Description |
|---|---|---|---|
| `a` | `Number` | `0` | Left operand. |
| `b` | `Number` | Node `Value` (`1`) | Right operand. |

---

### Random value

- **Op:** `RANDOM`
- **Output:** `Number`

Deterministic pseudo-random number generator (`SplittableRandom`) between `Min` and `Max` for a given `Seed`.

| Socket | Type | Default | Description |
|---|---|---|---|
| `Min` (`min`) | `Number` | `0` | Lower bound. |
| `Max` (`max`) | `Number` | `1` | Upper bound. |
| `Seed` (`seed`) | `Number` | `0` | Seed value. Wire a `Repeat` body's `Index` here for per-iteration randomness. |

**Parameters:**
- **Whole numbers**: When enabled, outputs a whole integer in `[ceil(min), floor(max)]` (both ends included).

---

## Vector

### Vector math

- **Op:** `VECTOR_MATH`
- **Output:** `Vector`

Component-wise and geometric 3D vector operations.

| Socket | Type | Default | Description |
|---|---|---|---|
| `vector` | `Vector` | `(0, 0, 0)` | First vector (`A` / `Vector`). |
| `other` | `Vector` | `(0, 0, 0)` | Second vector (`B` / `Normal` / `Multiplier` / `Max` / `Increment` / `Incident`). |
| `third` | `Vector` | `(0, 0, 0)` | Third vector (`Addend` / `Min` / `Reference`). |
| `factor` | `Number` | `1` | Scalar factor (`Scale` / `IOR`). |

**Operations:** `Add`, `Subtract`, `Multiply`, `Divide`, `Multiply add`, `Cross product`, `Project`, `Reflect`, `Refract`, `Faceforward`, `Scale`, `Normalize`, `Absolute`, `Negate`, `Minimum`, `Maximum`, `Floor`, `Ceil`, `Round`, `Fraction`, `Modulo`, `Wrap`, `Snap`, `Sine`, `Cosine`, `Tangent`.

---

### Vector measure

- **Op:** `VECTOR_MEASURE`
- **Output:** `Number`

Computes a scalar measurement from one or two vectors.

| Socket | Type | Default | Description |
|---|---|---|---|
| `A` (`vector`) | `Vector` | `(0, 0, 0)` | First vector. |
| `B` (`other`) | `Vector` | `(0, 0, 0)` | Second vector (hidden for `Length`). |

**Operations:** `Dot product`, `Length`, `Distance`.

---

### Separate XYZ

- **Op:** `SEPARATE_XYZ`
- **Outputs:** `Number` (`X`), `Number` (`Y`), `Number` (`Z`)

Splits a vector into three independently wireable `Number` outputs (`X`, `Y`, `Z`).

| Socket | Type | Default | Description |
|---|---|---|---|
| `vector` | `Vector` | `(0, 0, 0)` | Vector to split. |

---

### Combine XYZ

- **Op:** `VECTOR`
- **Output:** `Vector`

Builds a `Vector` from three `Number` inputs.

| Socket | Type | Default | Description |
|---|---|---|---|
| `x` | `Number` | `0` | X component. |
| `y` | `Number` | `0` | Y component. |
| `z` | `Number` | `0` | Z component. |

---

### Component

- **Op:** `COMPONENT`
- **Output:** `Number`

Extracts a single component (`0 = X`, `1 = Y`, `2 = Z`) from a vector.

| Socket | Type | Default | Description |
|---|---|---|---|
| `vector` | `Vector` | `(0, 0, 0)` | Input vector. |
| `axis` | `Number` | `1` (`Y`) | Axis index (`0 = X`, `1 = Y`, `2 = Z`). |

---

## Points

### Surface

- **Op:** `SURFACE`
- **Output:** `Surface`

Finds all empty cells immediately adjacent to occupied blocks in `geometry` along the specified axis and direction, sorted deterministically by `(Y, Z, X)`.

| Socket | Type | Default | Description |
|---|---|---|---|
| `geometry` | `Geometry` | Empty | Source geometry. |
| `axis` | `Number` | `1` (`Y`) | Axis index (`0 = X`, `1 = Y`, `2 = Z`). |
| `direction` | `Number` | `1` | Negative (`< 0`) or positive (`>= 0`) face normal. |

---

### Scatter

- **Op:** `SCATTER`
- **Output:** `Points`

Randomly selects up to `count` distinct positions from a `Surface` using `seed`.

| Socket | Type | Default | Description |
|---|---|---|---|
| `surface` | `Surface` | — | Surface locations to sample from. |
| `count` | `Number` | `3` | Number of points to pick. |
| `seed` | `Number` | `0` | Random seed. |

---

## Curve

Flagging any Curve node previews it as a green guide line in the 3D viewport.

### Curve

- **Op:** `CURVE`
- **Output:** `Curve`

Defines a custom 3D path from a list of control points (up to `4096` points).

**Parameters:**
- **Smooth**: Uses a Catmull-Rom spline instead of straight segments.
- **Closed**: Connects the last point back to the first.
- **Point list**: Edit coordinates, **Insert after**, **Remove**, or **Add point**.

---

### Curve line

- **Op:** `CURVE_LINE`
- **Output:** `Curve`

Creates a straight two-point curve from `Start` to `End`.

| Socket | Type | Default | Description |
|---|---|---|---|
| `Start` (`start`) | `Vector` | `(0, 0, 0)` | Start coordinate. |
| `End` (`end`) | `Vector` | `(16, 0, 0)` | End coordinate. |

---

### Curve circle

- **Op:** `CURVE_CIRCLE`
- **Output:** `Curve`

Creates a circular arc or full circle around `Center`.

| Socket | Type | Default | Description |
|---|---|---|---|
| `Center` (`center`) | `Vector` | `(0, 0, 0)` | Circle center. |
| `Radius` (`radius`) | `Number` | `8` | Circle radius (minimum `0.5`). |

**Parameters:**
- **Axis**: `X`, `Y` (default — flat on the ground), or `Z`.
- **Arc (degrees)**: Angle in `[-360, 360]` (default `360`).

---

### Instance on curve

- **Op:** `CURVE_INSTANCE`
- **Output:** `Geometry`

Places copies of `Asset` along `Curve` at regular intervals.

| Socket | Type | Default | Description |
|---|---|---|---|
| `Asset` (`asset`) | `Geometry` | Empty | Geometry to place at each sample. |
| `Curve` (`curve`) | `Curve` | Empty | Path to follow. |
| `Spacing` (`spacing`) | `Number` | `2` | Distance between copies (minimum `0.25`). |
| `Start offset` (`along`) | `Number` | `0` | Distance along the curve before the first copy. |

**Parameters:**
- **Align to curve** (default `on`): Rotates each copy in 90° quarter turns around Y so the asset's `+X` axis follows the curve tangent.
- **Connect panes, bars, fences, and walls**: Recalculates neighbor block connections on the output.

---

### Curve to points

- **Op:** `CURVE_POINTS`
- **Output:** `Points`

Resamples a `Curve` into deduplicated block coordinates (`Points`) for **Instance**.

| Socket | Type | Default | Description |
|---|---|---|---|
| `Curve` (`curve`) | `Curve` | Empty | Curve to sample. |
| `Spacing` (`spacing`) | `Number` | `2` | Sample spacing (minimum `0.25`). |
| `Start offset` (`along`) | `Number` | `0` | Starting distance along the curve. |

---

### Curve to blocks

- **Op:** `CURVE_BLOCKS`
- **Output:** `Geometry`

Voxelizes a `Curve` by filling every block the curve passes through.

| Socket | Type | Default | Description |
|---|---|---|---|
| `curve` | `Curve` | Empty | Curve to rasterize. |
| `Block state` (`block`) | `Block state` | `minecraft:stone_bricks` | Block state to place along the curve. |

**Parameters:**
- **Connect panes, bars, fences, and walls**: Recalculates neighbor block connections on the output.

---

## Interaction, guides and validation

How to use these is in [Handles, spline editing and checks](../user-guide/viewport-handles.md).

- **Handles** (`HANDLE`): one operator, with an Add menu entry per kind. Binding, mapping, limits, snapping and look are in Parameters. Merge Handles and Handle Output are `HANDLE_OUTPUT`; Transform Handles and Handle Switch are the ordinary Transform and Switch, which carry handles along with geometry.
- **Guides** (`GUIDE`): a line, arrow, label, marker, box, ring or dimension over the model.
- **Validation** (`VALIDATE`): checks a curve or geometry and passes it on with its findings. **Validation Gate** (`VALIDATION_GATE`) passes geometry only while there is no blocking error.
- **Curve tools**: **Curve measure**, **Curve sample** and **Curve trim** read a curve's length, a position along it, and a part of it. A trimmed curve keeps the numbers of its control points.

---

## Utility

### Switch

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

---

## Assembly & Subnets

### Assembly

- **Op:** `ASSEMBLY`
- **Output:** `Geometry`

A nested sub-graph (subnet). Double-click or press **Tab** to enter and edit its internal nodes; press **Tab** or **Ctrl Tab** to return to the parent graph.

- **Dynamic sockets:** Every `* input` node inside the subnet becomes an input socket on the `Assembly` node.
- **Save to group library:** Exports the subnet as a reusable `.lasm` group asset under **Assets → Groups**.

---

### Repeat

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

---

### Subnet Input Nodes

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

---

### Source

- **Op:** `SOURCE`
- **Output:** `Geometry`

Loads an external `.litematic`, `.lasm`, saved capture, or Heavymatic preset from **Assets → Sources**.

**Parameters:**
- **Asset path**: Relative path to the source file (resolved relative to the containing `.lasm` file).
- **Enter assembly**: Shown when **Asset path** ends with `.lasm` to open the linked assembly.

---

### Output

- **Op:** `OUTPUT`
- **Output:** *(Graph root / subnet output)*

Built-in terminal node of every graph and subnet. Cannot be deleted or copied. Its `geometry` input defines the published output of the assembly (used by **Bake**, **Link to scene**, and parent **Assembly** / **Repeat** nodes).

| Socket | Type | Default | Description |
|---|---|---|---|
| `geometry` | `Geometry` | Empty | Final geometry published by this graph or subnet. |
