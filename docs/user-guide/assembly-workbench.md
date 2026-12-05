# Assembly Workbench

Press **F6**, open **Windows → Assembly workbench**, and start with the shelf graph. To edit an existing schematic, select its object and choose **Edit in assembly workbench** in Properties. The source remains available to other placements.

[Open the clickable shelf mockup](../prototypes/assembly-workbench.html). The mockup stores its settings in the browser. Schematic export is available inside Minecraft.

## Build a shelf

1. Select **Rows** and set **Count** to five. The parent graph measures the complete shelf row, adds the clear gap and wires the resulting vector into the vertical array.
2. Double-click **Shelf Row** or select it in the assembly tree. Its named **Payload** input receives geometry from the parent. **Align Top** puts the bottom of the payload on the shelf’s exclusive upper Y plane and centers its footprint on X and Z. **Merge** combines the shelf and payload.
3. Select **Shelf** and click **Flag preview** to inspect the bare shelf in isolation. Right-drag to orbit and scroll to zoom. **Preview Output** shows the current assembly’s published branch. **Up one assembly** returns to the parent graph.
4. Drag from the output dot on a node to a named input on another. The inspector also lists compatible inputs. Middle-drag on the graph background to pan. Drag a node header to move it. **Add node → assembly** creates a subnet. Inside it, add and rename input nodes to expose sockets on the parent.
5. For a different payload, open **Asset library** and drag a schematic, saved capture, heavymatic preset or procedural assembly into the graph. Wire its output to the shelf row’s **Payload** input. Editable source paths resolve relative to the containing assembly file.

## Blocks, surfaces and overlap

- **Block** accepts a Minecraft block state, including properties. **Paint** is a Block Edit node. Select Add, Replace or Erase and paint directly on its flagged preview. **Place at origin** can start an empty shape. Undo reverses a stroke.
- **Bounds** exposes the minimum, exclusive maximum or size. **Component** extracts one axis. Add, Subtract, Multiply and Divide operate on block-grid integers. **Transform** supports offsets and quarter turns about Y.
- Connect geometry to **Surface**, choose axis and direction, and wire it to **Scatter**. Count and seed select distinct exposed face locations. Connect these points and an asset to **Instance**. Use **Transform** to adjust the asset origin before instancing.
- **Merge** gives its upper input priority at occupied cells. Chain merges for more layers. **Swap priority** reverses the order. Hover over a contested block to inspect its winning input. Air passes through. Painted erasures and **Cut** explicitly remove blocks.
- A heavymatic carries its regions, roles and colors through transforms, arrays and merges. Volumes draw as outlines in the workbench. Wire a region into **Cut** to use it as a block cutter.

## Save, link and bake

**Save assembly** stores the graph and its inline subassemblies in a version 2 `.lasm`. Older grouped assemblies retain their version 1 format and scene editing workflow. **Link to scene** inserts the graph’s published output into the active project. Vitruvius generates the placement schematic under a sibling `.workbench` directory when resolving a link. The graph and its source files are the editable originals.

**Bake assembly** uses the root Assembly Output, including while another node or subnet is flagged. **Bake this node** exports a selected geometry branch. The dialog identifies the source and shows its block and region counts. Choose a new name to write the blocks as a `.litematic` or the role volumes as a `.heavymatic`. Bake each format for a mixed result. Sources and existing exports are protected from accidental replacement.

Baking carries block states and block-entity data. Loose entities, scheduled ticks and simulation state are outside the workbench format. **Refresh sources** rereads the preview after a source file changes. Use **Reload** in the linked assembly’s Properties to refresh its scene placement.

## Stage 2 · Redstone Test Mode

Run the published assembly in an isolated Minecraft simulation with vanilla game logic. Provide pause, single-tick step, reset and lever interaction. Inspect hopper facing, destination inventory and actual item transfer. Reset should restore the authored graph output, inventories and initial test inputs. Acceptance fixtures should include a working hopper chain and one misaligned hopper, with the exact point of failure visible in the workbench.
