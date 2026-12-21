# Workbench operation index

Generated from the development branch’s AssemblyGraph.Op declaration. The input column lists declared socket keys. Some nodes add sockets dynamically. The output column shows the base type before user configuration.

| Operation | Help | Base type | Declared sockets |
|---|---|---|---|
| `ASSEMBLY` | [Assembly](../nodes/assembly.md) | GEOMETRY | — |
| `GEOMETRY_INPUT` | [Subnet Input Nodes](../nodes/subnet-input-nodes.md) | GEOMETRY | — |
| `NUMBER_INPUT` | [Subnet Input Nodes](../nodes/subnet-input-nodes.md) | NUMBER | — |
| `VECTOR_INPUT` | [Subnet Input Nodes](../nodes/subnet-input-nodes.md) | VECTOR | — |
| `BLOCK_STATE_INPUT` | [Subnet Input Nodes](../nodes/subnet-input-nodes.md) | BLOCK_STATE | — |
| `SURFACE_INPUT` | [Subnet Input Nodes](../nodes/subnet-input-nodes.md) | SURFACE | — |
| `POINTS_INPUT` | [Subnet Input Nodes](../nodes/subnet-input-nodes.md) | POINTS | — |
| `CURVE_INPUT` | [Subnet Input Nodes](../nodes/subnet-input-nodes.md) | CURVE | — |
| `BLOCK_STATE` | [Block state](../nodes/block-state.md) | BLOCK_STATE | — |
| `BLOCK` | [Block](../nodes/block.md) | GEOMETRY | block |
| `SHAPE` | [Shape generator](../nodes/shape.md) | GEOMETRY | size, thickness, param1, param2, block, fill, axis |
| `SOURCE` | [Source](../nodes/source.md) | GEOMETRY | — |
| `EDIT` | [Edit](../nodes/edit.md) | GEOMETRY | geometry |
| `TRANSFORM` | [Transform](../nodes/transform.md) | GEOMETRY | geometry, offset, turns, turnsX, turnsZ |
| `ARRAY` | [Array](../nodes/array.md) | GEOMETRY | geometry, step, count |
| `ALIGN_TOP` | [Align to side](../nodes/align-to-side.md) | GEOMETRY | asset, support |
| `MERGE` | [Merge](../nodes/merge.md) | GEOMETRY | upper, lower, mask |
| `CUT` | [Cut](../nodes/cut.md) | GEOMETRY | geometry, cutter |
| `CLIP` | [Clip](../nodes/clip.md) | GEOMETRY | geometry, center, direction, distance |
| `BOUNDS` | [Bounds](../nodes/bounds.md) | VECTOR | geometry |
| `NUMBER` | [Value / Integer](../nodes/value.md) | NUMBER | — |
| `ADD` | [Add / Subtract / Multiply / Divide](../nodes/arithmetic.md) | NUMBER | a, b |
| `SUBTRACT` | [Add / Subtract / Multiply / Divide](../nodes/arithmetic.md) | NUMBER | a, b |
| `MULTIPLY` | [Add / Subtract / Multiply / Divide](../nodes/arithmetic.md) | NUMBER | a, b |
| `DIVIDE` | [Add / Subtract / Multiply / Divide](../nodes/arithmetic.md) | NUMBER | a, b |
| `MATH` | [Math](../nodes/math.md) | NUMBER | a, b, c |
| `VECTOR_MATH` | [Vector math](../nodes/vector-math.md) | VECTOR | vector, other, factor |
| `VECTOR_MEASURE` | [Vector measure](../nodes/vector-measure.md) | NUMBER | vector, other |
| `VECTOR` | [Combine XYZ](../nodes/combine-xyz.md) | VECTOR | x, y, z |
| `COMPONENT` | [Component](../nodes/component.md) | NUMBER | vector, axis |
| `SEPARATE_XYZ` | [Separate XYZ](../nodes/separate-xyz.md) | NUMBER | vector |
| `SURFACE` | [Surface](../nodes/surface.md) | SURFACE | geometry, axis, direction |
| `SCATTER` | [Scatter](../nodes/scatter.md) | POINTS | surface, count, seed, spacing, density |
| `MASK` | [Mask](../nodes/mask.md) | SURFACE | geometry, clearance |
| `INSTANCE` | [Instance](../nodes/instance.md) | GEOMETRY | asset, points |
| `SWITCH` | [Switch](../nodes/switch.md) | GEOMETRY | index |
| `CURVE` | [Curve](../nodes/curve.md) | CURVE | — |
| `CURVE_LINE` | [Curve line](../nodes/curve-line.md) | CURVE | start, end |
| `CURVE_CIRCLE` | [Curve circle](../nodes/curve-circle.md) | CURVE | center, radius |
| `CURVE_POINTS` | [Curve to points](../nodes/curve-to-points.md) | POINTS | curve, spacing |
| `CURVE_INSTANCE` | [Instance on curve](../nodes/instance-on-curve.md) | GEOMETRY | asset, curve, spacing, along |
| `CURVE_BLOCKS` | [Curve to blocks](../nodes/curve-to-blocks.md) | GEOMETRY | curve, block |
| `OUTPUT` | [Output](../nodes/output.md) | GEOMETRY | geometry |
| `REPEAT` | [Repeat](../nodes/repeat.md) | GEOMETRY | count |
| `RANDOM` | [Random value](../nodes/random-value.md) | NUMBER | min, max, seed |
| `NULL` | [Null](../nodes/null.md) | GEOMETRY | input |
| `MIRROR` | [Mirror](../nodes/mirror.md) | GEOMETRY | geometry |
| `GROUP` | [Group](../nodes/group.md) | GEOMETRY | geometry, mask, percent, seed |
| `BLAST` | [Blast](../nodes/blast.md) | GEOMETRY | geometry |
| `REPLACE` | [Replace](../nodes/replace.md) | GEOMETRY | geometry, block, percent, seed |
| `SHELL` | [Shell](../nodes/shell.md) | GEOMETRY | geometry, block, thickness |
| `OBJECT_MERGE` | [Object merge](../nodes/object-merge.md) | GEOMETRY | — |
| `DOT` | [Dot](../nodes/dot.md) | GEOMETRY | input |
| `NOISE` | [Noise](../nodes/noise.md) | FIELD | scale, offset, seed, octaves, roughness |
| `FIELD_MATH` | [Field math](../nodes/field-math.md) | FIELD | field, field2, factor |
| `FIELD_REMAP` | [Field remap](../nodes/field-remap.md) | FIELD | field, low, high |
| `SAMPLE_FIELD` | [Sample field](../nodes/sample-field.md) | NUMBER | field, vector |
| `FILTER_POINTS` | [Filter points](../nodes/filter-points.md) | POINTS | points, field, threshold, seed |
| `PAINT_BY_FIELD` | [Paint by field](../nodes/paint-by-field.md) | GEOMETRY | geometry, field |
| `FIELD_INPUT` | [Field input](../nodes/field-input.md) | FIELD | — |
| `PYTHON` | [Python nodes](python.md) | GEOMETRY | geometry, geometry2, seed, a, b, c |
