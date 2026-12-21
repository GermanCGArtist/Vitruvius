# Expert projects

These practice designs use documented Workbench nodes. Results are expected checks and require in-game verification. Start each project with **File → New assembly**. Preview the final geometry and connect it to **Assembly Output**. Save checkpoints separately.

## City generator

[Companion study](../examples/city-generator.vgs) · [Run instructions and differences](../examples/README.md)

**Concept** Scale.

1. Build a building group with exposed height.
2. Array along X with Step (12,0,0), then along Z with Step (0,0,12).
3. Start with both counts 3.
4. Inspect node timing and block count.
5. Preview the published branch. Nine buildings appear. Counts 4 and 3 give twelve.

**Common pitfall** Large arrays can exceed the evaluation budget.

**Recovery** Reduce counts and inspect slow nodes.

## Redstone laboratory

[Companion study](../examples/redstone-laboratory.vgs) · [Run instructions and differences](../examples/README.md)

**Concept** Testing.

1. Build two hoppers facing into a chest in a disposable world.
2. Verify block states in Workbench and bake a schematic.
3. Place the fixture and add a known item to the first hopper.
4. Make a second fixture with one hopper facing away.
5. Preview the published branch. The aligned chain transfers items to the chest. The altered fixture fails at the changed hopper.

**Common pitfall** A preview cannot establish inventory transfer.

**Recovery** Check facing and inventories in the world. Isolated test mode requires separate verification.

## Python generator

[Companion study](../examples/python-generator.vgs) · [Run instructions and differences](../examples/README.md)

**Concept** Scripts.

1. Add Utility → Python.
2. Loop over range(16) for X and Z.
3. Compute height as int(4 + 3 * noise(x,0,z,scale=8,seed=seed)); fill stone from Y 0 to height minus 2 and set grass_block at height minus 1.
4. Apply with Ctrl Enter.
5. Preview the published branch. The tile covers 256 columns. Print geo.count() and repeat with the same seed.

**Common pitfall** geo.fill includes both endpoints and reversed endpoints still fill.

**Recovery** Guard the fill with if height > 1.

## AI-assisted builder

[Companion study](../examples/ai-assisted-builder.vgs) · [Run instructions and differences](../examples/README.md)

**Concept** MCP.

1. Read the MCP setup and permissions guide for your version.
2. Create a cube and inspect File → Graph script.
3. Ask a configured assistant to propose a size change.
4. Review the script and run it manually in a new assembly.
5. Preview the published branch. A 5 × 5 × 5 cube becomes 7 × 5 × 5. Compare bounds.

**Common pitfall** MCP availability depends on the configured host.

**Recovery** Use the manual Graph script route when no connector is configured.

## Procedural megabase

[Companion study](../examples/procedural-megabase.vgs) · [Run instructions and differences](../examples/README.md)

**Concept** Capstone.

1. Create floor, module and roof groups.
2. Expose dimensions and materials, align roof to module and merge.
3. Array modules in two directions.
4. Save, link to a scene and bake a separate schematic.
5. Preview the published branch. At 2 × 3 modules, six modules appear. Change a dimension, inspect alignment, save and reopen the project.

**Common pitfall** Linked scene placements may need a reload after changes.

**Recovery** Use Reload in Properties and verify the saved placement.

[Node reference](https://github.com/GermanCGArtist/Vitruvius/blob/main/docs/reference/nodes.md) · [Workbench guide](https://github.com/GermanCGArtist/Vitruvius/blob/main/docs/user-guide/assembly-workbench.md)
