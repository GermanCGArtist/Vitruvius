# Assembly Workbench examples

These Vitruvius GraphScripts build with vanilla blocks and require no external assets.

| Script | What to see at the defaults |
|---|---|
| [cube.vgs](cube.vgs) | A solid 3 × 3 × 3 stone-brick cube, 27 blocks. |
| [shelf.vgs](shelf.vgs) | Three five-block shelves, each with a centered barrel and one clear layer between rows. Expect 18 blocks across 5 × 8 × 1. |
| [pillar-starter.vgs](pillar-starter.vgs) | A 3 × 7 × 3 stone-brick shaft, 63 blocks. Select **Pillar** to edit **Width**, **Shaft height**, and **Shaft material**. |
| [pillar-solution.vgs](pillar-solution.vgs) | A 3 × 7 × 3 shaft between 5 × 1 × 5 polished-andesite courses. Expect 113 blocks across 5 × 9 × 5. |

## Run in Minecraft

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
