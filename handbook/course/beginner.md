# Beginner projects

These practice designs use documented Workbench nodes. Results are expected checks and require in-game verification. Start each project with **File → New assembly**. Preview the final geometry and connect it to **Assembly Output**. Save checkpoints separately.

## Staircase

[Companion study](../examples/staircase.vgs) · [Run instructions and differences](../examples/README.md)

**Concept** Offsets.

1. Make a stone Box (4,1,3).
2. Array four copies with Step (1,1,0).
3. Preview the published branch. Four rising treads occupy 7 × 4 × 3. Set Y step to 2 and expect height 7.

**Common pitfall** Zero Y makes a flat strip.

**Recovery** Restore Y step to 1.

## Garden wall

[Companion study](../examples/garden-wall.vgs) · [Run instructions and differences](../examples/README.md)

**Concept** Repetition.

1. Make a brick Box (3,3,1).
2. Array four copies with Step (3,0,0).
3. Preview the published branch. The wall spans 12 blocks. Count 6 gives 18 blocks.

**Common pitfall** Step larger than width leaves gaps.

**Recovery** Match X step to box width.

## Window

[Companion study](../examples/window.vgs) · [Run instructions and differences](../examples/README.md)

**Concept** Subtraction.

1. Make a wall Box (9,7,1).
2. Transform a Box (3,3,1) by (3,2,0).
3. Wire wall to Cut geometry and moved box to cutter.
4. Preview the published branch. Expect 54 blocks and a central 3 × 3 opening.

**Common pitfall** An unmoved cutter removes the corner.

**Recovery** Set cutter offset to (3,2,0).

[Node reference](https://github.com/GermanCGArtist/Vitruvius/blob/main/docs/reference/nodes.md) · [Workbench guide](https://github.com/GermanCGArtist/Vitruvius/blob/main/docs/user-guide/assembly-workbench.md)
