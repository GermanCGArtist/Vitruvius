# Assembly Workbench Academy

## Lesson 1 · Make a cube

Start with a solid 5 × 5 × 5 cube and learn to preview one node.

1. Press **F6**, then open **Windows → Assembly workbench**. Use **File → New assembly** for a blank graph.
2. With the pointer over the graph, press **Shift A** and search for **Shape generator**. Place the node and select **Box**.
3. In **Parameters**, set **Size** to `(5, 5, 5)`. Set both outline and fill to `minecraft:stone` for a uniform cube.
4. Use **R** on the selected geometry node or click its display flag to preview it. Press **Home** over the viewport to frame the model.
5. Connect the shape to the root **Assembly Output** so it becomes the published result. Save with **File → Save as**.

```mermaid
flowchart TD
    A["Shape generator · Box 5 × 5 × 5"] --> B["Assembly Output"]
```

**Check:** The preview should show 125 blocks. Clear **Fill block** and preview again to see the shell. Restore the fill when you want a solid cube.

## Lesson 2 · Build a shelf

Use **File → New shelf example** to open the documented starting graph. The row contains a shelf and a payload, and the parent repeats the row vertically.

1. Select **Rows** and set **Count** to five. Preview the published output.
2. Double-click **Shelf Row** to enter it. Inspect the **Payload** input, then select **Align to side** and verify **Top (+Y)**.
3. Preview **Shelf** with **Ctrl Shift click**. Use **Preview output** to see the shelf and payload together. Press **Tab** or choose **Up one assembly** to return.
4. Open **Assets → Sources** and drag a source into the graph. Wire its output to **Shelf Row → Payload**. Preview the parent and check that the replacement appears on each row.

```mermaid
flowchart TD
    A["Shelf"] --> C["Merge"]
    B["Payload input"] --> D["Align to side · Top"]
    A --> D
    D --> C
    C --> E["Shelf Row output"]
    E --> F["Rows · Array"]
    G["Measured row height + clear gap"] --> F
    F --> H["Assembly Output"]
```

**Check:** Five rows should have a clear gap between them. The parent measures the complete row, including its payload, to calculate the vertical step. If a replacement looks misplaced, inspect the payload origin and alignment in the subnet.

## Lesson 3 · Make a configurable pillar

Build a reusable pillar with adjustable height and material. Use a cylinder and expose its inputs through a group.

1. In a new assembly, add **Shape generator** and select **Cylinder**. Set **Size** to `(5, 12, 5)`, **Axis** to Y, and both blocks to `minecraft:stone_bricks`. Preview the shape.
2. Select the shape and press **Ctrl G** to group it. Enter the group with **Tab**. In **Parameters**, use **Expose** on the size and block-state inputs you want to control. For matching outline and fill, expose both or drive them from one block-state input.
3. Rename the exposed input nodes inside the group to clear names such as **Size** and **Stone**. If using a shared block-state input, wire it to both outline and fill before returning.
4. Return to the parent with **Tab**. Change the group’s size to `(5, 18, 5)` and choose another block state. Connect the group to the root output and preview.
5. Select the group and choose **Save to group library** in Parameters. Find it under **Assets → Groups** and drag in a copy to test independent settings.

```mermaid
flowchart TD
    A["Size input"] --> C["Cylinder generator"]
    B["Block state input"] --> C
    subgraph D["Pillar assembly"]
      A
      B
      C --> E["Group output"]
    end
    E --> F["Root output"]
```

**Check:** Changing the Y size should change the pillar height. If the material changes only on the surface, check the fill connection. Keep a single published branch connected to the group output before saving.
 
## References

- [Assembly Workbench user guide](https://github.com/GermanCGArtist/Vitruvius/blob/main/docs/user-guide/assembly-workbench.md)
- [Assembly Workbench node reference](https://github.com/GermanCGArtist/Vitruvius/blob/main/docs/reference/nodes.md)

The shelf lesson follows the documented example. The cube and pillar are practice exercises assembled from the documented nodes and controls.

## Keep building

| Level | Exercises | What to practise |
|---|---|---|
| [Beginner](course/beginner.md) | Staircase, wall and window | Step vectors, spacing and cutouts |
| [Intermediate](course/intermediate.md) | Eight designs from arches to battlements | Control a repeated module and swap variants |
| [Advanced](course/advanced.md) | Seven structural and terrain studies | Combine several groups and inspect their bounds |
| [Expert](course/expert.md) | Five projects from a city grid to a megabase | Budget large builds, test and automate |

The [example library](examples/README.md) contains related experiments. Some scripts deliberately use different dimensions or construction methods. Compare the output before modifying the graph. Use a disposable assembly when trying a script.
