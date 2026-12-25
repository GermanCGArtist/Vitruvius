# Assembly Workbench

Press **F6** and open **Windows → Assembly workbench** to start with a procedural shape. Choose **File → New shelf example** to follow the walkthrough below. The viewport is on the left and the graph is on the right. Toggle the inspector below the graph with **Parameters**, and drag the pane dividers to resize the workspace. To start from an existing schematic, select its object and choose **Edit in assembly workbench** in Properties.

[Open the clickable shelf mockup](../prototypes/assembly-workbench.html). The mockup stores its settings in the browser. Schematic export is available inside Minecraft. For socket and parameter details, see the [Assembly Workbench node reference](../reference/nodes.md).

Use **Layout → Graph only** when wiring a large network. This skips drawing the 3D preview while evaluation continues in the background. **Model only** gives the model the full workspace. **Split view** restores both panes. Open **Layout → Assembly tree** to browse nested assemblies, or **Assets** to open the library alongside the tree.

## Build a shelf

1. Select **Rows** and set **Count** to five. The parent graph measures the complete shelf row, adds the clear gap and wires the resulting vector into the vertical array.
2. Double-click **Shelf Row** or select it in the assembly tree. Its named **Payload** input receives geometry from the parent. **Align to side**, set to **Top (+Y)**, puts the bottom of the payload against the top of the shelf and centers its footprint on X and Z. **Merge** combines the shelf and payload.
3. Select **Shelf** and Ctrl Shift click it (or click **Preview** in the inspector) to inspect the bare shelf in isolation. **Preview output** shows the current assembly’s published branch. Tab or **Up one assembly** returns to the parent graph.
4. Drag from the output dot at the bottom of a node onto a named input on top of another, or onto the node itself to use its first free input that takes it. Drop a wire on empty canvas to add a node that takes it. The inspector also lists compatible inputs. **Shift A → Assembly → Assembly** creates a subnet. Inside it, add and rename input nodes to expose sockets on the parent.
5. For a different payload, open **Assets → Sources** and drag a schematic, saved capture, heavymatic preset or procedural assembly into the graph. Wire its output to the shelf row’s **Payload** input. Editable source paths resolve relative to the containing assembly file.

## Node graph

Nodes flow top to bottom: inputs sit along a node's top edge, its output dot on the bottom edge, and a clickable display-flag bar sits on the right end of geometry pills. Type and name labels appear beside each pill. Wire colours show the type (geometry teal, number grey, vector blue, surface yellow, points pink). In the graph's **Actions** menu, **Arrange selected** (`L`) applies a layered layout to two or more selected nodes without moving the camera. **Network box** (`Shift O`) wraps selected nodes in a colored box or lets you drag a region around nodes. A network box owns its nodes, as in Houdini: drag it by its title bar or the band just inside its border and its nodes (and any boxes nested in it) move with it. Drop a node into a box to add it; drag a member toward the edge and the box grows to hold it; drag it fully out to remove it, or use **Remove from network box** in the node's right-click menu. Dragging a box's edge resizes it. Right-click a box's title bar for **Color** (swatches, a full picker with hex entry, or the default), **Fit box to its nodes** and **Select contained nodes**. Nodes have a **Color** menu too, which recolors every selected node; **Default color** returns them to their category color. Colors and box membership are saved in the `.lasm` file. Enable **Trackpad navigation** for two-finger pan with `Cmd`/`Ctrl`+scroll zoom, or clear it for mouse wheel zoom. **Invert trackpad pan** changes the swipe direction.

After each preview, every node it evaluated shows an info line under its name: the block count and size of its output (or the point count for surfaces and scatters) and the time the node itself took, not counting its inputs. Times turn amber from 50 ms and red from 250 ms, so the slow node stands out. The line fades while a new preview is running. Nodes the previewed node does not pull from are not evaluated and show nothing. The Parameters panel repeats the info for the selected node, with its exact bounds. **Actions > Show node info** above the graph hides the info lines.

When the preview fails, the node that caused it gets a red outline and a red **!** badge on its top-right corner. Hover the badge to read the error, such as a missing input, a wrong input type, division by zero or an assembly that exceeds the evaluation budget. If one input is to blame, its socket gets a red ring, and hovering that socket shows the same message. A failure inside an assembly node marks the assembly node; enter it to see the node inside that failed. The status bar under the viewport still shows the message too.

The graph uses Blender's node editor keys while the pointer is over it. The keys under *Assembly workbench* and *Editor* in Liskov's Shortcuts window can be rebound.

| Key or mouse | Does |
|---|---|
| LMB click / drag | Select / move a node; drag on empty canvas to box select (Shift adds, Ctrl removes) |
| Shift click | Add to or remove from the selection |
| Ctrl Shift click | Preview this node in the 3D view |
| Double click, Tab | Enter an assembly node; Tab or Ctrl Tab leaves it |
| Drag from an input | Pull its wire off to move it elsewhere or drop it |
| Ctrl RMB drag, or Y then LMB drag | Cut every wire the stroke crosses |
| Alt RMB drag | Connect two nodes using the first free compatible input |
| Shift Alt RMB drag | Connect two nodes and choose the input |
| Ctrl Shift RMB drag | Combine two geometry outputs with Merge or two number outputs with Add |
| RMB | Node menu (on a node) or Add menu (on the canvas) |
| Shift A | Open Add submenus or type to see live matches. Click a result or press Enter to add the top match. The new node follows the pointer. |
| G | Move the selected nodes, or the selected network box with its nodes and nested boxes (LMB or Enter confirms, RMB or Esc cancels, Ctrl snaps to the grid) |
| Shift D | Duplicate the selection and move the copies |
| Ctrl C / Ctrl V | Copy and paste selected nodes with their internal wires |
| Drop a node onto a compatible wire | Splice the node into the highlighted connection (works on drag or `G` move) |
| Shift O | Wrap selection in a Houdini network box, or drag to draw a box region |
| L | Arrange selected nodes (2+ selected) in place without moving the camera |
| R / Flag bar | Preview the selected node / click the right-edge strip on a geometry pill |
| X, Delete | Delete the selection |
| Ctrl X | Dissolve: delete and join what fed the nodes to what they fed |
| F | Make links from each selected node into the next one below it |
| H | Collapse or expand the selected nodes |
| Q | Bypass or enable the selected nodes |
| Ctrl G / Ctrl Alt G | Group the selection into an assembly node / ungroup it |
| F2 | Rename |
| A / Alt A / B | Select all / none / box select |
| Home / Num . | Frame all nodes / the selection |
| MMB drag, Wheel / Trackpad | Trackpad mode: 2-finger scroll pans 2D, `Cmd`/`Ctrl`+scroll zooms (`Ctrl`+MMB drag also zooms). Mouse mode: wheel zooms, `Ctrl`/`Shift`+wheel pans. |
| P | Show or hide Parameters |
| Cmd Z / Ctrl Z, Cmd Shift Z / Ctrl Shift Z | Undo and redo (moves included). The Workbench also has Undo and Redo buttons. Each step stores only the nodes that changed. |

The 3D preview keeps its camera while you edit: changing or moving the model never moves the view. It frames the model when an assembly opens, when another node is previewed, and on Home or Num . with the pointer over it. MMB drag orbits, Shift MMB drag pans and the wheel zooms about the pointer. Num 1, 3 and 7 give the front, right and top views (Ctrl for the opposite side), Num 9 turns around, Num 4, 6, 8 and 2 orbit in steps.

To move through a large build, hold the right mouse button and fly, as in the scene editor: move the mouse to look around, `W` `A` `S` `D` to move, `Q` and `E` to go down and up, `Shift` to go three times faster, and turn the wheel (while flying) to set the speed. The pointer is hidden while you fly and comes back where you pressed. The base speed follows how far you were zoomed out, so a large asset is as quick to cross as a small one; the status bar shows the speed. Flying switches the viewport to perspective; press Num 5 or clear **Perspective** above the viewport to go back to the orthographic view.

## Shapes and group assets

- **Shift A → Generate → Shape Generator** adds procedural geometry with editable size, shell, axis and block states. Clear **Fill block** for a hollow shape. The workbench toolbar also opens the sketch and palette editor for patterned shapes and custom 2D sketches.
- Drag a numeric field left or right to adjust it. Ctrl-click to type a value. One drag makes one undo step.
- Click **Drive** next to an unwired number, vector, or block-state input to create a connected node with the current default. For example, on **Array**, click **Drive** next to **count**. The new Value node is selected so you can edit its value or wire its output to other nodes. You can also add a Value node from **Shift A → Input → Value** and wire it yourself. Number inputs use whole values. For axis inputs, use 0 for X, 1 for Y, and 2 for Z. Transform rotation inputs take quarter turns.
- Select nodes and press **Ctrl G**, then enter the group with **Tab**. In Parameters, click **Expose** below a free input to give the parent group a named socket with the same default. You can also select an unwired Value, Combine XYZ, or Block State node and click **Expose on parent assembly**. This keeps its value and all outgoing wires. Back in the parent, edit number, vector, and block-state values directly on the group or connect their sockets to other nodes. Block-state inputs can drive a Block node or a Shape generator’s outline and fill. Rename a control by renaming its input node inside the group.
- Select a group and choose **Save to group library** in Parameters. **Assets → Groups** shows reusable `.lasm` assets with thumbnails. Drag one into a graph to add an editable copy with its own parameter values.

## Blocks, surfaces and overlap

- Click **Browse blocks…** on a Block node, Block State node or exposed assembly block-state parameter to pick from model thumbnails, search by name or ID, or filter by category. The **Block state** field accepts properties such as `minecraft:cobblestone_stairs[facing=east,half=top]`. Disconnect a wired block-state input to edit the local value.
- New Block nodes have **Complete beds** enabled. A bed produces both the foot and head, with the selected part at the node origin. Disable the option to place a single half. Older Block nodes retain their saved behavior until enabled. Imported multi-block structures keep the cells saved in the schematic. Transform and Array move or copy both halves, and Merge or Cut can still affect each cell independently. Use a schematic source for other multi-block structures you want to bring in as a unit.
- A door Block node generates matching upper and lower halves. Enable **Single door half** when you want to place just the selected half.
- **Paint** is a Block Edit node. Select Add, Replace or Erase and paint directly on its flagged preview. **Place at origin** can start an empty shape. Undo reverses a stroke.
- **Bounds** exposes the minimum, exclusive maximum or size. In **Transform**, choose 0, 90, 180 or 270 degrees for each axis. The node rotates positions and block states around X, then Y, then Z about the origin, and applies the offset last. Connected **turnsX**, **turns** and **turnsZ** inputs override the corresponding pickers in quarter turns. Minecraft supports upside-down stairs and some stair quarter turns. If any block in a structure has no state for the requested orientation, Transform identifies the block in its error. Beds can rotate around Y.
- **Transform handle** (Houdini's handle): select a Transform node and its handle appears in the viewport on the block the pivot lands on. Press `T` (move), `R` (rotate), `E` (scale) or `Insert` (pivot) with the pointer over the viewport, or use the buttons beside **Perspective**. Move: drag an arrow along its axis, a square in its plane, or the dot in the screen plane. Rotate: drag a ring in quarter turns about that world axis. Scale: drag a cube to scale along the node's own axis, or the centre to scale evenly, in whole blocks (1 to 64). Pivot: moves the point scaling and turning go about, and offsets the node so the result stays put; **Centre pivot** in Parameters puts it in the middle of the output. Each drag is one undo step and writes the node's Offset, rotation, **Scale** and **Pivot** parameters. Order is Houdini's: scale, rotate (both about the pivot), then offset. A part whose parameter is wired or referenced is greyed out. The handle also works on a node that sits on a schematic source, so you can place a schematic by dragging it.
- Connect geometry to **Surface**, choose axis and direction, and wire it to **Scatter**. Count and seed select distinct exposed face locations. Connect these points and an asset to **Instance**. Use **Transform** to adjust the asset origin before instancing.
- **Block mask** (Points) picks faces by block and orientation. **Blocks** lists the blocks to pick, separated by commas: `dirt, grass_block`, wildcards such as `*_log`, and state properties such as `oak_log[axis=y]` or `*_stairs[facing=north]` to pick by the block's own orientation. Blank picks every block; **Exclude these blocks** picks every block except those. The **Faces** checkboxes choose which sides count (Up by default). **Clearance** is how many free cells a face needs in front of it: 1 means exposed, 8 means eight empty blocks above an upward face, 0 also picks covered faces. Air never blocks a face. Like Surface, it gives the cell in front of each face, so wire it into **Scatter** and **Instance** to place things on it.
- **Scatter**'s **Min spacing** keeps picked points apart: no two are closer than this many blocks (1 or less turns it off). Count is then the most points to pick. Example: saplings on open dirt, more than 7 blocks apart: Source > Block mask (Blocks `dirt, grass_block`, Faces Up, Clearance 8) > Scatter (Count 1000, Min spacing 8) > Instance with a Block node of `oak_sapling` as the asset.
- **Merge** gives its upper input priority at occupied cells. Chain merges for more layers. **Swap priority** reverses the order. Hover over a contested block to inspect its winning input. Air passes through. Painted erasures and **Cut** explicitly remove blocks.
- To use a schematic as a mask, add it as a Source and connect it to Merge's **mask** socket. Occupied cells in the mask let upper-layer blocks and erasures through at matching positions. Enable **Invert mask** to apply the upper layer only where the mask is empty. Mask materials and role volumes do not contribute to the output, and upper and lower role volumes pass through independently.
- **Clip** (`Shift A -> Geometry -> Clip`) removes blocks on one side of specified axes (`Off`, `Keep +`, `Keep -`) or an arbitrary plane (`Direction` + `Distance`) relative to bounds center or an absolute origin.
- **Connect panes, bars, fences, and walls** rebuilds connections where a node adds or removes neighbors. Wall arms and posts also respond to blocks above them. Preview and bake use the resulting states. With the option off, each cell keeps its authored state.
- A heavymatic carries its regions, roles and colors through transforms, arrays and merges. Volumes draw as outlines in the workbench. Wire a region into **Cut** to use it as a block cutter.

## Switch, Null, bypass, integers and relative references

- **Switch** (`Shift A -> Utility -> Switch`) passes one of its inputs through, like Houdini's Switch or Blender's. **Select input** picks the input (0 is the leftmost); wire or reference it to switch procedurally. Choose **Switch type** (geometry, number, vector, block state, curve, ...) and the number of **Inputs**. An empty input gives empty geometry, 0, or air. Type `switch` in `Shift A` for typed variants.
- **Null** (`Shift A -> Utility -> Null`) passes its input through unchanged, like Houdini's Null. Use it as a named, fixed point in the network (for example `OUT_walls`) to put the display flag on, reference, or wire from, so you can change what is upstream without rewiring. Set its **Type** to pass numbers, vectors, block states or curves; type `null` in `Shift A` for typed variants.
- **Bypass** (`Q`, the node's right-click menu, or **Bypass** in Parameters) switches a node off without deleting it, like Houdini's bypass flag or Blender's mute. A bypassed node fades and gets a yellow bar. It passes its first wired input of its own type through unchanged (a bypassed Transform leaves the geometry where it was, a bypassed Math gives its first input). With no such input it gives nothing: empty geometry, 0, or air. A bypassed Switch passes its first input. Press `Q` again to enable it. The flag is saved with the graph.
- **Integer parameters.** Value nodes and number inputs have a **Type: Float / Integer** choice, as in Houdini's parameter interface. Integers round and show a whole-number field, also on the parent assembly. `Shift A -> Input -> Integer` adds one directly, and **Drive** creates Integer nodes for whole-number sockets (count, seed, turns, axis, shell thickness).
- **Relative references** replace long wires. Right-click a parameter in Parameters and choose **Copy parameter**, then right-click another one and choose **Paste relative reference**. The parameter now follows the copied one, also across assembly levels (`../` climbs one level). The field shows `= ch("../Rows/count")`; the socket dot turns into an accent diamond, and a dotted line links nodes in the same network. You can also type a path such as `../Rows/count` in the same menu. References keep working when you rename nodes, group them (Ctrl G) or ungroup (Ctrl Alt G). A wire on the same input wins over a reference. Loops and type mismatches show as errors.
- **Expressions** do math on references, like a Houdini parameter. Right-click a number parameter and type an expression in **Reference path or expression**, for example `ch("../Rows/count") * 2 + 1`, then press Enter. Paths follow the same rules as references, and a path with one step reads the node's own parameter (`ch("count")`). Vector parameters need a component (`ch("Wall/size.y")`). You can use `+ - * / % ^`, comparisons that give 1 or 0, `pi`, `e`, `min`, `max`, `abs`, `floor`, `ceil`, `round`, `trunc`, `sqrt`, `pow`, `clamp(x, lo, hi)`, `sin`/`cos`/`tan` in degrees, and `if(condition, then, else)`. The field shows `= ch("Rows/count") * 2 + 1`. Expressions store node IDs, so they keep working when you rename, group or ungroup nodes, just like references. Only number parameters take expressions.

## Mirror, groups and replacing blocks

- **Mirror** (`Shift A -> Geometry -> Mirror`) flips a copy of the geometry along X, Y or Z and keeps the original next to it, so you only build one half. By default the plane sits on the far side of the geometry, so the copy attaches to it. Turn on **Share the middle row** for an odd width with one middle row, or turn off **Plane at the far side** and type a **Plane position** (whole numbers lie between blocks). Stairs, doors, logs and other directional blocks turn to match. Along Y, stairs and slabs flip top and bottom.
- **Group** (`Shift A -> Groups -> Group`) gives a set of blocks a name, like Houdini's Group. It picks blocks by **Only block** (such as `stone_bricks`), **Only inside a box**, a **Mask** geometry wired in (only where the mask has blocks), and a random **Percent** picked by **Seed**. All the conditions you set must hold. Groups follow the blocks through Transform, Array, Merge, Mirror, Instance and assemblies.
- **Blast** deletes a group's blocks, or **Keep only the group**. Unlike Cut, it does not erase anything underneath when merged later.
- **Replace blocks** swaps one block for another: every block, only **Replace block**, only a group, or only a random **Percent**. That is quick weathering, for example 30 % of `stone_bricks` to `mossy_stone_bricks`, and another Replace for cracked bricks with another seed. **Keep block properties** keeps stairs facing the same way when you swap their material.
- **Hollow / fill** hollows a solid down to a **Wall thickness**, or **Fill inside** fills the inside of a closed shell with a block. **Layer by layer** works on each Y layer alone, which fills rooms that have no roof and hollows walls while keeping floors.
- **Instance** has **Random turns**: each copy turns 0, 90, 180 or 270 degrees about Y, picked by Seed and position.
- **Repeat** has **For each connected piece**, like Houdini's For-Each Connected Piece: the body runs once per piece of its first geometry input (blocks touching by a face), and Index counts the pieces.

## Network tools

- **Object merge** (`Shift A -> Utility -> Object merge`) brings in another node's geometry by name, without a wire: `OUT_walls` on the same level, `../OUT_walls` one level up, or `Tower/OUT_roof` inside an assembly. Pair it with Null nodes named `OUT_...`. Names are not updated when you rename the node.
- **Dots** reroute wires: **Alt click** a wire to put a dot on it, then move the dot. `Shift A -> Utility -> Dot` adds one too.
- **Sticky notes**: `Shift A -> Sticky note`. Double-click a note to edit its text. Drag it anywhere on it, resize it from its edges and corner, and change its colour from its right-click menu.
- **Template (ghost in preview)** in a geometry node's right-click menu or Parameters shows its geometry as a see-through outline while another node is displayed, like Houdini's template flag.
- **Freeze result** keeps a node's last result and stops recomputing it, whatever changes upstream, like Houdini's lock flag. Use it on slow parts that are done. It lasts for the session: after opening the file, the first preview computes the node once.
- **Presets** on an assembly node save the current values of its inputs by name (**Save preset**) and apply them again from the **Presets** list, like Houdini's parameter presets. They are saved with the assembly, also in the group library.

## Curves

- **Curve** draws a path through points you edit in Parameters (Add point, Insert after, Remove), optionally **Smooth** (Catmull-Rom) and **Closed**. **Curve line** runs from Start to End; **Curve circle** takes a center, radius, axis and arc angle.
- **Instance on curve** places copies of an asset every **Spacing** blocks along the curve, from **Start offset**. With **Align to curve**, each copy turns in quarter turns about Y so the asset's +X follows the curve. Use **Transform** to set the asset's origin first.
- **Curve to points** resamples a curve into points for **Instance**, and **Curve to blocks** fills every block the curve passes through (rails, paths, walls).
- Flag a curve node to see it as a green guide line in the viewport; Instance on curve and Curve to blocks show their curve with the result.

## Viewport

Use **Fit** above the viewport to bring the entire model back into view. Use **Frame all** above the graph to show every node. The two controls work independently.

The viewport draws a ground grid on y = 0 with a line per block (coarser when zoomed out) and brighter lines every 16 blocks, the X axis in red and the Z axis in blue, plus a small axis gizmo. Toggle them with **Grid** and **Axes** above the viewport.

## Repeat and random values

- **Repeat** (`Shift A -> Assembly -> Repeat`) runs its body once per iteration. Press **Tab** to edit the body like a group. Its **Index** input counts 0, 1, 2... and stays inside the body. Every other body input appears as a socket on the Repeat node, next to **Count**. A new Repeat moves its input one block along X per iteration, so it starts out as a row.
- By default the results of all iterations merge, later iterations on top. Enable **Feed back each iteration** to pass each result into the body's first geometry input and output only the last one, for growth that builds on itself. With a count of 0 the input passes through unchanged.
- A Repeat runs at most 4096 iterations, and all of them share the graph's evaluation budget.
- **Random value** (`Shift A -> Math -> Random value`) outputs a number from **Min** to **Max**, picked by **Seed**. The same seed always gives the same number. Enable **Whole numbers** to get integers with both ends included. Inside a Repeat body, wire **Index** (or Index plus an offset) into Seed to get a different value each iteration.

## Noise and fields

A **field** gives every block position a value, normally from 0 to 1. Field sockets and wires are light blue. Use fields to scatter by density and to texture geometry automatically.

- **Noise** (`Shift A -> Field -> Noise`) makes a seeded field. **Noise type** is Perlin, Simplex, Value, Voronoi distance, Voronoi cells or White. **Scale** is the feature size in blocks. **Octaves** adds finer layers, and **Roughness** sets how strong they are. **Ridged** folds the noise into sharp crests for veins, cracks and rivers. **Flat** gives every Y layer the same pattern. Turn it off to texture walls and volumes. **Offset** slides the pattern. Every setting except the type can be wired or referenced.
- **Field math** combines A and B with Add, Subtract, Multiply, Minimum, Maximum, Mix, Difference or Screen. An unwired B is a constant. Multiply masks one field by another, Minimum intersects masks and Maximum unites them.
- **Remap** maps Low to 0 and High to 1, either Linear or Smooth. **Threshold** turns a field into a 0 or 1 mask, and **Band** keeps the values between Low and High. **Invert** flips the result.
- **Sample field** reads a field at one position as a number.
- **Scatter** has a **Density** input. With a field wired in, points are picked in proportion to the field, and never where the field is 0. Without it, Scatter picks exactly as before.
- **Filter points** keeps the points where a field reaches **Threshold**. With **Random by value** on, it keeps each point with the field's value as its chance.
- **Paint by field** textures geometry automatically. Each block gets the last palette entry its field value reaches. A blank entry keeps the original block. For example: 0 keeps the block, 0.45 gives cobblestone and 0.7 gives mossy cobblestone.

**Previewing a field:** every field node that the preview evaluated shows a thumbnail left of its pill. The Parameters panel shows a larger top view, and hovering it gives the block and its value. Flag a field node to show it in the viewport as an image lying on the ground. **Viewport relief** lifts each block by its value, like a height map. Hover the viewport to read values. **Preview size** and **Preview corner** choose the square that is sampled. The Y of the corner is the layer shown.

## Align to a bounding-box face

Connect the geometry you want to move to **asset** and the fixed geometry to **support**. Choose **Side** in **Align to side**. It puts the asset against that outside face and centers it on the other two axes. The node outputs the moved asset. Use **Merge** with the support if you want to keep both. Existing **Align Top** nodes default to **Top (+Y)**.

For custom alignment, build a translation with **Bounds**, **Separate XYZ**, **Math**, **Combine XYZ**, and **Transform**. To place the asset against **East (+X)** and line up the minimum Y and Z edges, subtract the asset’s Bounds **min** from the support’s Bounds **max** on X and from the support’s Bounds **min** on Y and Z. Use Separate XYZ on each Bounds output, set each Math node to **Subtract** with the asset coordinate on **B**, and connect the three results to Combine XYZ. Wire Combine XYZ to Transform’s **offset** and the asset to **geometry**. Bounds **max** is exclusive, so the two faces touch without sharing a cell. Measure the rotated asset if you apply rotation before alignment.

## Math and vectors

- **Shift A → Math → Math** provides full Blender floating-point scalar operations grouped by Functions, Comparison, Rounding (`Round`, `Floor` down, `Ceil` up, `Trunc`, `Fract`, `Wrap`, `Snap`, `Pingpong`, `Modulo`), Trigonometric (`Sine`, `Cosine`, `Tangent`, `Arcsine`, `Arccosine`, `Arctangent`, `Arctan2`, hyperbolic), and Conversion (`Radians`, `Degrees`), plus a **Clamp (0..1)** toggle. Search any operation directly in `Shift A` (e.g., type `round` or `ceil`).
- **Shift A → Vector** includes full Blender **Vector Math** (`Add`, `Subtract`, `Multiply`, `Divide`, `Multiply Add`, `Scale`, `Cross Product`, `Project`, `Reflect`, `Refract`, `Faceforward`, `Normalize`, `Floor`, `Ceil`, `Round`, `Fraction`, `Wrap`, `Snap`, trig) and **Vector Measure** (`Dot Product`, `Length`, `Distance`).
- **Separate XYZ** exposes three independently wireable numeric outputs. **Combine XYZ** builds a vector from three numbers. **Component** remains available for extracting one axis.
- Math and Vector nodes evaluate in floating-point precision and round cleanly to whole blocks at voxel and count inputs.

## Save, link and bake

**File → Save as** lets you choose the assembly name and destination folder. The first save also asks for a destination. The file is a version 2 `.lasm` containing the graph and its inline groups. Save As keeps source links aimed at their original files. Use **File → New scene project** to create a scene project from scratch or **File → New assembly** to start a graph. **Link to scene** inserts the graph’s published output into the active project. Vitruvius generates the placement schematic in a sibling `.workbench` directory when resolving a link.

Use **Geometry > Assign role** between a block source (such as Shape Generator) and Assembly Output. Choose a terrain role (default DIG). The node outputs only role boxes covering occupied blocks, preserving holes. Rename the node to name the region. For multiple roles, merge separate Assign role branches. To export the original blocks too, bake the upstream node separately.

**Bake** uses the root Assembly Output, including while another node or subnet is flagged. **Bake this node** exports a selected geometry branch. The dialog identifies the source and shows its block and region counts. Choose an export folder and a new name to write the blocks as a `.litematic` or the role volumes as a `.heavymatic`. Bake each format for a mixed result. Sources and existing exports are protected from accidental replacement.

**File → Auto-reload from disk** (enabled by default) watches the open `.lasm` file and automatically reloads it (preserving camera and selection) whenever an external tool or CLI updates it while there are no unsaved edits. **File → Graph script…** opens a compact text view where you can dump the current level to GraphScript, copy it, or paste and run a script in one undoable step.

Baking carries block states and block-entity data. Loose entities, scheduled ticks and simulation state are outside the workbench format. **Refresh sources** rereads the preview after a source file changes. Use **Reload** in the linked assembly’s Properties to refresh its scene placement.

## Stage 2 · Redstone Test Mode

Run the published assembly in an isolated Minecraft simulation with vanilla game logic. Provide pause, single-tick step, reset and lever interaction. Inspect hopper facing, destination inventory and actual item transfer. Reset should restore the authored graph output, inventories and initial test inputs. Acceptance fixtures should include a working hopper chain and one misaligned hopper, with the exact point of failure visible in the workbench.

## Python node

**Add > Utility > Python** is Houdini's Python SOP for the workbench: a script that edits geometry where math and
the other nodes get awkward (terrain from formulas, L-systems, mazes, per-block rules). The script runs on a built-in
Python subset inside the mod: no install, no file or network access, and a step limit so an endless loop stops with
an error instead of freezing the game.

`geo` is the output and starts as a copy of **Input 1**; `geo1` and `geo2` are the inputs (read only); `a`, `b`, `c`
are the number sockets (their own values while unwired) and `seed` seeds the `random` module.

```python
import math
for x in range(32):
    for z in range(32):
        h = int(4 + 3 * noise(x, 0, z, scale=12, seed=seed) + a)
        for y in range(h):
            geo.set(x, y, z, "minecraft:stone" if y < h - 1 else "minecraft:grass_block")
print(geo.count(), "blocks")
```

| Call | Does |
|---|---|
| `geo.set(x, y, z, "minecraft:stone")` | Places a block (`stone` alone means `minecraft:stone`) |
| `geo.get(x, y, z)`, `geo.has(x, y, z)` | The block there, or `None`; whether there is one |
| `geo.remove(x, y, z)`, `geo.clear()` | Removes one block, or all |
| `geo.role_box(x1,y1,z1,x2,y2,z2,role,name)` | Adds one inclusive Heavymatic box without generating blocks. The name is optional. |
| `geo.assign_role(role,name)` | Converts current blocks into exact boxes, retaining existing regions. The name is optional. |
| `geo.clear_roles()` | Removes all role boxes, preserving blocks. |
| `geo.fill(x1, y1, z1, x2, y2, z2, block)` | Fills a box (`None` empties it) |
| `geo.blocks()`, `geo.positions()` | `[(x, y, z, block), ...]`, `[(x, y, z), ...]` |
| `geo.bounds()`, `geo.count()` | `(minx, miny, minz, maxx, maxy, maxz)` or `None`; number of blocks |
| `geo.merge(other, dx, dy, dz)`, `geo.copy()`, `new_geo()` | Combine geometries |
| `geo.group(name)`, `geo.groups()`, `geo.add_to_group(name, x, y, z)` | Named groups (as the Group node makes). `set()` and `fill()` keep a block in its groups, like Replace blocks, so you can repaint tagged blocks and later nodes still find them. `remove()` and `merge()` take the block out of its groups |
| `noise(x, y, z, scale=16, seed=0, octaves=1)` | Perlin noise, 0 to 1 |
| `hash(x, y, z, seed)` | A repeatable random number 0 to 1 per position |

The language covers numbers, strings, lists, tuples, dicts, `if/elif/else`, `for`/`while` with `break`/`continue`,
`def` with defaults, `lambda`, `global`, list and dict comprehensions, slicing, f-strings, `import math` and
`import random`, and the usual built-ins (`range`, `len`, `min`, `max`, `sum`, `sorted`, `enumerate`, `zip`...). There
are no classes, `try`, or other modules. Errors show on the node with their line; `print()` output shows under the
code.

### Code editor features

For a 31 × 60 × 128 excavation, connect Python to Assembly Output and bake as `.heavymatic`. Both corners are included.

```python
geo.role_box(0, 0, 0, 30, 59, 127, "DIG", "Pit")
```

For a connected shape or scripted blocks, use `geo.assign_role("DIG")` instead. Available roles are DIG, CLEAR, FLOOD, FILL, PROTECT, STAIRS and CUSTOM. Bounds include role boxes. Block counts exclude them.

For large generators, use `geo.fill` for uniform runs. Both endpoints are included. A single call can replace the inner loop of a terrain generator. Guard against empty runs because reversed endpoints also fill a box.

```python
for x in range(96):
    for z in range(96):
        height = int(12 + 8 * noise(x, 0, z, scale=20, seed=seed))
        if height > 1:
            geo.fill(x, 0, z, x, height - 2, z, "stone")
        if height > 0:
            geo.set(x, height - 1, z, "grass_block")
```

Scripts normally execute sequentially on the background preview worker. Use separate nodes for independently editable stages so the preview cache can reuse unchanged results. The console retains the latest output for up to 256 nodes with nonempty output.

### Parallel generation

Put `# @parallel 16 workers=4` on the **first line** to run the same script 16 times with up to four workers. Each task generates one independent part. This example grows a 4 × 4 grove.

```python
# @parallel 16 workers=4
import random
x = (task_index % 4) * 12
z = (task_index // 4) * 12
h = random.randint(7, 12)
geo.fill(x-2, h-3, z-2, x+2, h, z+2, "oak_leaves[persistent=true]")
geo.fill(x, 0, z, x, h-1, z, "oak_log")
geo.add_to_group("roots", x, 0, z)
```

- `task_index` runs from zero to `task_count - 1`. Each task has fresh variables and an independent random stream seeded by `task_seed`. The original node `seed` stays constant. Use it for continuous noise across tile boundaries.
- Keep the task count and inputs fixed. Change only `workers` to tune performance. Use `workers=1` for a sequential reference. Omitting `workers` uses up to four workers, reserving two logical processors when possible.
- Tasks start with **empty** `geo`. They can read `geo1` and `geo2`. Outputs overlay a copy of Input 1 in increasing task order. Later blocks replace earlier blocks and their group memberships. Removing a block only affects the current task. Use a downstream node to carve the combined result.
- Prints follow task order. If a task fails, the whole evaluation fails. The 50 million step budget is divided evenly across 1–256 tasks. The combined result is limited to one million blocks.
- Keep scripts that depend on earlier writes in normal mode. Small jobs and simple fills may be faster without task scheduling and merging.

The Python node uses a Houdini-style code editor with:
- **Syntax highlighting & sticky line gutter:** Highlights keywords, built-ins (`geo`, `geo1`, `geo2`, `noise`, `hash`, `math`, `random`), methods, numbers, f-string `{...}` interpolations, `"minecraft:..."` block IDs, matching brackets, 4-space indent guides, current line, and syntax/runtime error lines (click the error in the status bar to jump directly to the failing line).
- **Context-aware autocomplete & calltips:** Suggests `geo.` / `geo1.` / `geo2.` / `math.` / `random.` members, built-ins, local variables/functions defined in your script, and Minecraft block IDs inside quotes, plus an inline signature calltip showing the active argument.
- **Snippets, Find & Replace, Pop-out & External Editor:** Load built-in templates from **Snippets**, pop the editor into a full resizable window (**Pop Out** / `Alt+E`) with an optional **API** reference sidebar, or click **External…** to open the script in your OS editor and auto-reload on save.

| Key | Does |
|---|---|
| `Ctrl+Enter` | Apply and run script immediately (or click away) |
| `Ctrl+Space` | Open / refresh autocomplete |
| `Tab` / `Shift+Tab` | Accept completion, or 4-space indent / dedent selection |
| `Enter` | Smart auto-indent (adds 4 spaces after `:`) |
| `Ctrl+/` | Toggle `# ` comments on line or selection |
| `Ctrl+D` | Duplicate current line or selection |
| `Alt+Up` / `Alt+Down` | Move line(s) up or down |
| `Ctrl+F` / `Ctrl+H` | Find / Find & Replace |
| `Alt+E` | Toggle Pop-Out expanded editor window |
