# Organize and edit a building scene

Work in a copy of the project from [Start here](../start.md#place-your-first-schematic). By the end you will have a reusable assembly of two parts and an array that repeats it.

## Build a reusable segment

1. Enter the editor with **F6**. In **Scene**, select the active project's schematic. Press **F** to frame it. Hold the right mouse button and use **W**, **A**, **S**, **D** to fly. Middle-drag orbits the view.
2. Drag a second schematic from the **Asset Browser** into the scene. Move it with the gizmo or with **G**, an axis key, a block count and **Enter**. In a typed move, **Esc** cancels the gesture.
3. Select both rows and use **Ctrl+G** to create an assembly. Expand it and check that both parts are inside. Move the assembly two blocks along X and confirm that both parts follow. Undo with **Ctrl+Z**.
4. Select the assembly and use **+ Array** in **Properties**. Set **Count** to 3, disable the relative offset, and set a constant X offset large enough to leave a gap between copies. Inspect the spacing from **Top view** and save with **Ctrl+S**.

| Tool | When to use it |
|---|---|
| Folder | Organize rows in the scene tree. |
| Assembly | Move or repeat several parts together. |
| Relative offset | Base the spacing on the bounds built so far. |
| Constant offset | Set spacing explicitly in blocks. |
| Realise array | Turn the copies into separate objects for individual edits. |

## Resolve overlaps

Put two differently colored schematic objects where a few solid blocks overlap. Open **Issues** in **Scene** and inspect the overlap. Bring one object to the front with **Shift+PgUp** and compare the overlapping area. The frontmost object's solid blocks win at shared positions. Air leaves the other object's blocks visible.

Use **+ Boolean** on an object when the cut should use a specific target. **Difference** removes the target's occupied cells from the object. **Intersect** keeps the shared cells. Preview the result before choosing **Apply Boolean → .litematic**, which bakes it to a new schematic file.

## Diagnose the scene

- Missing windows. Press **Tab** to show them or use **Windows → Reset layout**.
- A row is present with no visible hologram. Check the eye icon and frame the selected row. If the editor camera has moved beyond loaded chunks, return toward the player.
- An object will not move. Check its padlock and whether you selected a read-only linked assembly. Use **Open source** to edit the reusable original or **Make local** for independent changes.
- Array spacing changes after editing the segment. Inspect the relative offset. Switch to a constant offset for fixed block spacing.

**Practice.** Build a two-axis grid by adding a second Array modifier along Z. With three copies along X and two along Z, expect six segments. Save and inspect the [material requirements](planning.md).

[Editor reference](https://github.com/GermanCGArtist/Vitruvius/blob/docs/handbook-masterplan/docs/user-guide/editor.md)
