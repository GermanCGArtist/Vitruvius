# Advanced projects

These practice designs use documented Workbench nodes. Results are expected checks and require in-game verification. Start each project with **File → New assembly**. Preview the final geometry and connect it to **Assembly Output**. Save checkpoints separately.

## Gothic cathedral

[Companion study](../examples/gothic-cathedral.vgs) · [Run instructions and differences](../examples/README.md)

**Concept** Nesting.

1. Build a wall bay Box (7,12,2).
2. Cut a narrow rectangular opening and a tapered Pyramid above it, merging the cutters with a one-layer overlap.
3. Group the bay, expose material and Array four times at (7,0,0).
4. Add an opposing wall and roof as separate groups.
5. Preview the published branch. Four bays span 28 blocks. Inspect each group and the root output.

**Common pitfall** A taper can leave a gap above the opening.

**Recovery** Overlap the two cutters by a layer.

## Spiral tower

[Companion study](../examples/spiral-tower.vgs) · [Run instructions and differences](../examples/README.md)

**Concept** Repeating offsets.

1. Build a central column Box (1,16,1).
2. Add Repeat with Count 16.
3. Inside, use Index for vertical offset and Index modulo 4 to select among four transformed step positions using Switch.
4. Merge the result with the column.
5. Preview the published branch. Steps cycle through four positions as they rise. Count 8 gives two circuits.

**Common pitfall** Index starts at zero and rotation uses quarter turns.

**Recovery** Use modulo 4 for the switch and Index for height.

## Procedural tree

[Companion study](../examples/procedural-tree.vgs) · [Run instructions and differences](../examples/README.md)

**Concept** Randomness.

1. Build a trunk Box (1,6,1) of oak log.
2. Align an Ellipsoid (5,4,5) of persistent oak leaves to its top and Merge.
3. On a ground Box (20,1,20), wire Surface to Scatter with Count 8 and Seed 12.
4. Instance the tree on the points with Random turns.
5. Preview the published branch. Up to eight trees appear. Repeating the seed reproduces positions.

**Common pitfall** Scatter can place neighboring trees too close.

**Recovery** Enable Min spacing 5 and inspect the reduced count.

## Parametric aqueduct

[Companion study](../examples/parametric-aqueduct.vgs) · [Run instructions and differences](../examples/README.md)

**Concept** Adaptive dimensions.

1. Build an arch bay from a wall and cutter.
2. Group it and expose width as an integer input.
3. Drive both the wall width and Array Step X from that control using Combine XYZ.
4. Set Count 4.
5. Preview the published branch. Width 7 gives span 28. Width 9 gives span 36 when cutters and wall are updated together.

**Common pitfall** A fixed shape width with a driven step creates gaps.

**Recovery** Inspect both geometry size and array step.

## Industrial pipe network

[Companion study](../examples/industrial-pipe-network.vgs) · [Run instructions and differences](../examples/README.md)

**Concept** Paths.

1. Create Curve lines from (0,0,0) to (8,0,0), from (8,0,0) to (8,0,8), and from (8,0,0) to (8,6,0).
2. Convert each to blocks with iron and Merge.
3. Preview the published branch. Three runs meet at one junction. View from above and the side.

**Common pitfall** Different endpoints can leave gaps.

**Recovery** Use identical coordinates at the junction.

## Modular storage hall

[Companion study](../examples/modular-storage-hall.vgs) · [Run instructions and differences](../examples/README.md)

**Concept** Dependencies.

1. Build a storage bay from a floor and barrel rows.
2. Group it and expose width.
3. Array three bays along X using width as step.
4. Use Bounds size on the row, add an aisle gap of 2 to its Z component, and Array two rows along Z.
5. Preview the published branch. Six bays appear. Increase barrel count and check aisle spacing.

**Common pitfall** Measure the completed row for its depth.

**Recovery** Connect Bounds after the first Array.

## Terrain generator

[Companion study](../examples/terrain-generator.vgs) · [Run instructions and differences](../examples/README.md)

**Concept** Fields.

1. Make a stone Box (32,4,32).
2. Add Noise with Scale 12 and Seed 5.
3. Use Paint by field with stone, dirt and grass block palette thresholds.
4. Flag the field to inspect its pattern, then flag the geometry.
5. Preview the published branch. A 32 × 32 patch has coherent material regions. Scale 6 gives smaller features.

**Common pitfall** Painting changes material only.

**Recovery** Construct varying height separately with a validated generator.

[Node reference](https://github.com/GermanCGArtist/Vitruvius/blob/main/docs/reference/nodes.md) · [Workbench guide](https://github.com/GermanCGArtist/Vitruvius/blob/main/docs/user-guide/assembly-workbench.md)
