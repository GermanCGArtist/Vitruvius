# Intermediate projects

These practice designs use documented Workbench nodes. Results are expected checks and require in-game verification. Start each project with **File → New assembly**. Preview the final geometry and connect it to **Assembly Output**. Save checkpoints separately.

## Roman arch

[Companion study](../examples/roman-arch.vgs) · [Run instructions and differences](../examples/README.md)

**Concept** Curves.

1. Add Curve with points (0,0,0), (0,5,0), (2,7,0), (4,7,0), (6,5,0), (6,0,0).
2. Enable Smooth and connect Curve to blocks with stone bricks.
3. Preview the published branch. An arch path rises over an opening. Disable Smooth to compare straight segments.

**Common pitfall** Misplaced Y coordinates flatten the arch.

**Recovery** Flag the curve and check each point.

## Modular facade

[Companion study](../examples/modular-facade.vgs) · [Run instructions and differences](../examples/README.md)

**Concept** Reuse.

1. Make a Box (5,7,1); cut a 3 × 3 opening at (1,2,0).
2. Group the result with Ctrl G, expose a material input and save the group to the library.
3. Array three copies at (5,0,0).
4. Preview the published branch. Three bays span 15 blocks. Change the group material and inspect all bays.

**Common pitfall** An array shares one source’s settings.

**Recovery** Use separate group copies for individual variation.

## Watchtower

[Companion study](../examples/watchtower.vgs) · [Run instructions and differences](../examples/README.md)

**Concept** Stacking.

1. Make a Frame shape (7,5,7) and merge a floor Box (7,1,7) at the origin.
2. Array this storey twice at (0,5,0).
3. Transform a roof Box (7,1,7) to (0,10,0) and Merge.
4. Preview the published branch. Two open storeys and roof reach height 11.

**Common pitfall** A roof at Y 9 overlaps the upper frame.

**Recovery** Move the roof to Y 10.

## Pitched roof

[Companion study](../examples/pitched-roof.vgs) · [Run instructions and differences](../examples/README.md)

**Concept** Relationships.

1. Make a Box base (9,1,9) and a Pyramid (9,5,9) with top size 0.
2. Align the pyramid to the base with Align to side, Top, and Merge.
3. Drive roof height from width using floor(width / 2) + 1 in a number expression.
4. Preview the published branch. Width 9 gives height 5. Try width 13 with matching footprints and height 7.

**Common pitfall** A wired input overrides its expression.

**Recovery** Disconnect the wire and inspect the reference path.

## Suspension bridge

[Companion study](../examples/suspension-bridge.vgs) · [Run instructions and differences](../examples/README.md)

**Concept** Distribution.

1. Create a smooth Curve through (0,8,0), (8,5,0), (16,8,0).
2. Convert it to blocks for the cable.
3. Use Instance on curve with a vertical Box (1,4,1), spacing 4 and alignment off.
4. Transform the asset down before instancing; merge a deck Box (17,1,3).
5. Preview the published branch. Hangers follow the curve. Inspect their lower ends against the deck and adjust height or offset.

**Common pitfall** Constant-length hangers do not all reach the deck.

**Recovery** Inspect individual samples and adjust the design for variable lengths.

## Weathered wall

[Companion study](../examples/weathered-wall.vgs) · [Run instructions and differences](../examples/README.md)

**Concept** Noise.

1. Make a stone-brick Box (24,8,1).
2. Connect Noise to Paint by field.
3. Set Scale 6, Seed 3 and Flat off.
4. Set palette 0 to keep, 0.45 to cobblestone and 0.7 to mossy cobblestone.
5. Preview the published branch. Patches vary across the wall. Change Seed to 4 to rearrange them.

**Common pitfall** Flat repeats the pattern along Y.

**Recovery** Turn Flat off.

## Configurable doorway

[Companion study](../examples/configurable-doorway.vgs) · [Run instructions and differences](../examples/README.md)

**Concept** Switches.

1. Cut a Box (2,3,1) at (2,0,0) from a Box (7,5,1).
2. Transform a matching infill to (2,0,0).
3. Add a geometry Switch with Input 0 empty and Input 1 wired to infill.
4. Merge switch and frame.
5. Preview the published branch. Select input 0 for an open doorway and 1 for a filled doorway.

**Common pitfall** Switch indices begin at zero.

**Recovery** Check the selected input and its wire.

## Castle battlements

[Companion study](../examples/castle-battlements.vgs) · [Run instructions and differences](../examples/README.md)

**Concept** Alignment.

1. Make a wall Box (15,5,3).
2. Array a Box (1,2,3) five times at (3,0,0).
3. Transform the array to (1,5,0) and Merge with the wall.
4. Preview the published branch. Five merlons sit at X 1, 4, 7, 10 and 13. Height is 7.

**Common pitfall** A wrong Y offset embeds the merlons.

**Recovery** Set the offset to (1,5,0).

[Node reference](https://github.com/GermanCGArtist/Vitruvius/blob/main/docs/reference/nodes.md) · [Workbench guide](https://github.com/GermanCGArtist/Vitruvius/blob/main/docs/user-guide/assembly-workbench.md)
