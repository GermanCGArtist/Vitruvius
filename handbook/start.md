# Start here

Install Vitruvius, place a schematic hologram, and preview an excavation in a disposable Minecraft world. The diagrams show what to look for at each checkpoint.

## Install Vitruvius

**Result.** In a world, **F6** opens the Vitruvius editor. Back in gameplay, **H** opens Heavymatica.

```mermaid
flowchart TD
    instance["Minecraft 26.3 Fabric instance"]
    vitruvius["Vitruvius 2.0 build"]
    dependencies["Fabric API and Liskov"]
    mods["Instance mods folder"]
    world["Launch and enter a test world"]
    instance --> mods
    vitruvius --> mods
    dependencies --> mods
    mods --> world
```

1. Create a Minecraft **26.3** Fabric instance with **Java 25** and **Fabric Loader 0.19.3 or newer**.
2. Choose a Vitruvius 2.0 prerelease for Minecraft 26.3. Put its JAR, Fabric API for 26.3, and Liskov **0.4.0+mc26.3 or newer** for 26.3 in that instance's `mods` folder. This branch builds against Liskov `0.4.4+mc26.3`. [Vitruvius releases](https://github.com/GermanCGArtist/Vitruvius/releases) · [Liskov releases](https://github.com/GermanCGArtist/Liskov/releases)
3. If upgrading an existing instance, close the game and back up your worlds and schematic files. Remove any Vitruvius 1.x or standalone Heavymatica JAR from the instance before launching. The 2.0 client includes Heavymatica and reads `.litematic` files directly. On first launch with Liskov, legacy schematics and settings are copied into `<game>/liskov/local/`.
4. Enter a disposable world. Press **F6** and look for the editor toolbar and **Scene** window. Press **F6** again to return to gameplay, then press **H** and look for **Placements** and **Presets**.

If Fabric stops at launch, check the Minecraft version and the JARs in the instance selected by the launcher. If **F6** works and **H** hides the selection, return to gameplay first. [Vitruvius requirements and installation](https://github.com/GermanCGArtist/Vitruvius/blob/docs/handbook-masterplan/README.md#requirements) · [Mod manifest](https://github.com/GermanCGArtist/Vitruvius/blob/docs/handbook-masterplan/src/main/resources/fabric.mod.json)

## Place your first schematic

**Result.** A named project contains one schematic object. Its hologram lines up with a spot you picked in the world.

```mermaid
flowchart TD
    file[".litematic file"] --> browser["Asset Browser"]
    browser --> scene["Active project in Scene"]
    scene --> preview["Hologram at world coordinates"]
    scene --> save["Saved project"]
```

1. Copy a small `.litematic` you want to use into `<game>/liskov/local/schematics/`. Join the disposable world and stand near a clear, flat area.
2. Press **F6**, click **New project** in **Scene**, and name it `First Schematic`. Check that the project is active so the new object lands in it.
3. Open the **Asset Browser** with **Ctrl+Shift+A**. Find the file and drag its tile onto the flat area in the 3D view. Look for its row under the active project and a hologram in the world.
4. Select the object. Try **G**, **X**, **5**, **Enter** to move the hologram five blocks along X. Check its position in **Properties** and press **Ctrl+Z** if you prefer the original spot.
5. Press **Ctrl+S** and then **F6**. The hologram remains visible in gameplay. The scene and its saved placement are available under `<game>/liskov/local/schematics/Projects/`.

If the tile is missing, check that the file is in the Liskov directory for the active instance and clear the Asset Browser search. If the object is in **Scene** but hard to find, select its row and press **F** to frame it. Check the row's eye icon if the hologram is hidden.

**Try it.** Move the object two blocks up and inspect it from gameplay, then return to the editor and undo. Use **G**, **Y**, **2**, **Enter** for the move. [Editor guide](https://github.com/GermanCGArtist/Vitruvius/blob/docs/handbook-masterplan/docs/user-guide/editor.md)

## Preview an excavation

**Result.** A small **DIG** region shows a cut through terrain. Switch to **WIREFRAME** to see its boundary against the restored terrain from the same viewpoint.

```mermaid
flowchart TD
    box["Solid box intersecting terrain"] --> dig["Heavymatic with DIG role"]
    dig --> on["ON shows cutaway and outline"]
    dig --> wire["WIREFRAME shows terrain and outline"]
    dig --> off["OFF shows terrain"]
```

1. In a disposable world, find a loaded slope you can view from the side. Press **F6** and choose **Add → Shape generator**. Make a solid **Box** about 5 blocks along X, 4 along Y, and 5 along Z.
2. Use the move gizmo to overlap the box with the slope. Leave one side facing you so you can see where the preview meets the ground.
3. In the Shape Generator, set **Output** to **Heavymatic** and choose **DIG**. Give it a new name such as `Practice Cut`, then click **Create heavymatic**. This saves a preset and places it at the shape's position.
4. Leave the editor with **F6**, press **H**, and select `Practice Cut` in **Placements**. Use **Cutaway** to cycle through the following modes. Keep the same viewpoint for the comparison.

| Mode | What to look for |
|---|---|
| **ON** | The cutaway and the region outline. |
| **CUT ONLY** | The cutaway with the outline hidden. |
| **WIREFRAME** | The region outline against normal terrain. |
| **OFF** | Normal terrain with the region outline hidden. |

5. Switch back to **ON**, then return to **WIREFRAME** and look for the same blocks to reappear. The cutaway changes client rendering. Actual excavation requires breaking world blocks through gameplay or a separate world-editing operation.

If the outline appears with no visible cut, check that the placement is shown, its region is visible, the role is **DIG**, and the box intersects solid terrain in a loaded chunk.

**Try it.** Find the placement mode that preserves the bank's silhouette while showing the boundary. Choose **WIREFRAME** and compare it with **ON**. [Shape Generator guide](https://github.com/GermanCGArtist/Vitruvius/blob/docs/handbook-masterplan/docs/user-guide/shape-generator.md)
