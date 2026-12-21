# Lay out an excavation with Heavymatica

Start with the practice cut from [Start here](../start.md#preview-an-excavation). Work in a disposable world. A preset describes reusable geometry and region roles. A placement gives that preset a position, orientation and visibility in the world.

## Inspect and reuse the boundary

1. In gameplay, press **H**. In **Placements**, select the practice cut and use **Cutaway** to cycle between **ON**, **CUT ONLY**, **WIREFRAME**, and **OFF**. Remain at the same viewpoint so you can compare the cut against the restored terrain.
2. In **Presets**, use **Place** beside the saved preset to place another copy. Select it in **Placements**. Use **Move to player** to anchor it at your current block position, then try **Rotate** and **Mirror** to orient it. For a useful comparison, put the two placements far enough apart that their regions are easy to distinguish.
3. Return to the first placement. Use its region visibility and placement **Shown in world** toggle to isolate the part you are inspecting. Use the window's **Outlines** toggle when you want to hide outlines globally.
4. Use **Export (Manhattan / LLM)** if you need to inspect or hand off the area definition. With the optional Manhattan bridge available, the window also offers **Send to Manhattan**. Check the selected placement and its destination before using the bridge.

## Choose a region role

| Role | Purpose |
|---|---|
| **DIG** | Mark the excavation volume and preview where terrain would be removed. |
| **CLEAR** | Mark a separate clearing volume. It also participates in the terrain cutaway. |
| **FLOOD** | Mark an area intended for flooding. |
| **FILL** | Mark a volume intended for filling. |
| **PROTECT** | Mark a region intended to be preserved. |
| **STAIRS** | Mark the staircase shaft for a dig. This role requires Manhattan API 2 support for the staircase operation. |
| **CUSTOM** | Mark an area with a project-specific purpose. |

The cutaway masks terrain in the client view. The placement and its role describe work, and changing the cutaway mode lets you inspect the original blocks. Actual terrain changes come from gameplay or a separate world-editing operation.

## Diagnose a missing cutaway

- An outline is visible but the ground is intact. Check for **WIREFRAME** mode, then confirm that a visible **DIG** or **CLEAR** region intersects terrain in loaded chunks.
- The second placement obscures the first. Hide one placement temporarily and compare again from the same viewpoint.
- **Send to Manhattan** is absent. Check that the optional Manhattan bridge is available. The placement preview works independently.
- **H** affects the editor selection. Leave the editor with **F6** and open Heavymatica from gameplay.

**Practice.** Keep one placement in **WIREFRAME** as a boundary reference and the other in **ON** where it crosses a bank. Identify the terrain behind the cut, then switch the second placement to **OFF** and compare.

[Region role source](https://github.com/GermanCGArtist/Vitruvius/blob/docs/handbook-masterplan/src/main/java/dev/vitruvius/heavymatica/core/RegionRole.java)
