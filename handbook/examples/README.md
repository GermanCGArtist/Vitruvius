# Assembly Workbench examples

These Vitruvius GraphScripts build with vanilla blocks and require no external assets.

| Script | What to see at the defaults |
|---|---|
| [cube.vgs](cube.vgs) | A solid 3 × 3 × 3 stone-brick cube, 27 blocks. |
| [shelf.vgs](shelf.vgs) | Three five-block shelves, each with a centered barrel and one clear layer between rows. Expect 18 blocks across 5 × 8 × 1. |
| [pillar-starter.vgs](pillar-starter.vgs) | A 3 × 7 × 3 stone-brick shaft, 63 blocks. Select **Pillar** to edit **Width**, **Shaft height**, and **Shaft material**. |
| [pillar-solution.vgs](pillar-solution.vgs) | A 3 × 7 × 3 shaft between 5 × 1 × 5 polished-andesite courses. Expect 113 blocks across 5 × 9 × 5. |

## Run in Minecraft
 
On the handbook branch, save your work and copy any unsaved script text before closing Graph script. Choose **File → Handbook examples**. Selecting a study opens a fresh assembly and replaces the script buffer. Review the text and press **Run script**. To use a downloaded file instead, follow these steps.


1. Load a world and press **F6**. Open **Assembly workbench** from the editor’s window menu.
2. Use **File → New assembly** for each example. If the new assembly opens with a starter node, you can leave it in place. The script rewires **Assembly Output** to the example.
3. Open **File → Graph script…**, replace the text with the contents of the chosen `.vgs` file, then click **Run script**.
4. Compare the viewport to the table. Use **Ctrl Z** to undo the script in one step. Save the assembly from **File** if you want to keep it.

## Pillar exercise

1. Run the starter and select **Pillar**. Change **Width** to 5 and **Shaft height** to 10. Check that the shaft becomes 5 × 10 × 5, then restore the defaults.
2. Enter **Pillar**. Use **Add** to make the trim two blocks wider than the shaft. Feed that width into X and Z on a **Combine XYZ** node with Y set to 1. Feed the resulting size into a box-shaped **Shape generator**. Expose a block-state control and wire it to both the outline and fill.
3. Use **Align to side** on its default **Top (+Y)** face to seat the shaft on the base, then use a second **Align to side** to seat a copy of the base on the raised shaft. Merge all three pieces and wire the result to the inner **Assembly Output**.
4. Return to the parent graph. With the finished assembly’s **Shaft height** set to 10, the trim should still touch the shaft and the total size should be 5 × 12 × 5 at the default width. Compare to the solution in a separate assembly.

## Run from the Vitruvius source checkout

Pass the path to your copy of the example to the Gradle task. With the example alongside the source checkout:

```sh
./gradlew workbenchCli --args="run ../examples/cube.vgs --out cube.lasm --eval --slice 0"
./gradlew workbenchCli --args="validate cube.lasm"
```

[Assembly Workbench guide](https://github.com/GermanCGArtist/Vitruvius/blob/main/docs/user-guide/assembly-workbench.md) · [GraphScript and CLI reference](https://github.com/GermanCGArtist/Vitruvius/blob/main/docs/user-guide/mcp-server.md) · [Node reference](https://github.com/GermanCGArtist/Vitruvius/blob/main/docs/reference/nodes.md)


## Supplementary projects

Each file is a self-contained study for a project in the handbook masterplan. The bridge, cathedral, pipes, city and megabase use simplified geometry. The Redstone Laboratory builds block states for testing after placement in Minecraft. The Terrain Generator and Spiral Tower use compact height and phase calculations.

| Project | GraphScript | What to check |
|---|---|---|
| Staircase | [staircase.vgs](staircase.vgs) | Six treads rise one block per step along X. |
| Garden Wall | [garden-wall.vgs](garden-wall.vgs) | Five cobblestone panels repeat with one-block gaps. |
| Window | [window.vgs](window.vgs) | A centered 3 × 3 opening cuts through the wall. |
| Roman Arch | [roman-arch.vgs](roman-arch.vgs) | An arch band repeats across the arcade. This study covers the curved spans. |
| Modular Facade | [modular-facade.vgs](modular-facade.vgs) | Enter Bay to edit the window module. Every copy updates. |
| Watchtower | [watchtower.vgs](watchtower.vgs) | The cap sits flush on the shaft and overhangs its footprint. |
| Pitched Roof | [pitched-roof.vgs](pitched-roof.vgs) | Height rises toward the central ridge and falls symmetrically. |
| Suspension Bridge | [suspension-bridge.vgs](suspension-bridge.vgs) | Paired hanging runs follow a stepped sag. The deck is a voxel study. |
| Weathered Wall | [weathered-wall.vgs](weathered-wall.vgs) | Noise drives the field palette. Change Seed to move the patches. |
| Configurable Doorway | [configurable-doorway.vgs](configurable-doorway.vgs) | Set the integer selector to 0 for a wall and 1 for an opening. |
| Castle Battlements | [castle-battlements.vgs](castle-battlements.vgs) | The row of merlons aligns flush with the wall top. |
| Gothic Cathedral | [gothic-cathedral.vgs](gothic-cathedral.vgs) | Repeated aisle bays frame a nave. This is a massing study of nesting. |
| Spiral Tower | [spiral-tower.vgs](spiral-tower.vgs) | A stepped helix climbs around the core. The phase table approximates a circular sample. |
| Procedural Tree | [procedural-tree.vgs](procedural-tree.vgs) | Change the random seed to vary trunk height. The canopy remains seated on top. |
| Parametric Aqueduct | [parametric-aqueduct.vgs](parametric-aqueduct.vgs) | Increase Count on Spans and watch the deck length match the new footprint. |
| Industrial Pipe Network | [industrial-pipe-network.vgs](industrial-pipe-network.vgs) | Two paths meet at a right angle. This graph represents pipe routes with solid voxels. |
| Modular Storage Hall | [modular-storage-hall.vgs](modular-storage-hall.vgs) | Edit the storage row count. The floor sizes itself to the storage footprint. |
| Terrain Generator | [terrain-generator.vgs](terrain-generator.vgs) | A deterministic piecewise height field gives each column a grass cap. |
| City Generator | [city-generator.vgs](city-generator.vgs) | The grid repeats a whole block along two axes. Buildings are massing volumes. |
| Redstone Laboratory | [redstone-laboratory.vgs](redstone-laboratory.vgs) | Four isolated switch-and-lamp stations are spaced for in-world testing after placement. |
| Python Generator | [python-generator.vgs](python-generator.vgs) | Changing the Python node’s first numeric input changes the number of upright columns. |
| AI-Assisted Builder | [ai-assisted-builder.vgs](ai-assisted-builder.vgs) | Use the same script with MCP run_script. Verify that three tower modules appear in Preview. |
| Procedural Megabase | [procedural-megabase.vgs](procedural-megabase.vgs) | Two rows of modules sit on the shared deck. This capstone produces a structural layout. |
