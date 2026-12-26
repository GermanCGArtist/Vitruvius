# Handles, spline editing and checks in the Workbench viewport

An assembly can show **guides** (lines, labels and markers drawn over the model), **handles** (things you drag or click to change its parameters) and **findings** (what is wrong with it, and where). None of them are blocks: they are left out of bakes, exports and linked placements.

Everything here works in the Assembly Workbench viewport. A placed asset in the main editor scene does not show its handles; open the assembly to use them.

## Try it

**File > New from example** opens an ice pipe, a tower, a wall, a tree or the shelving. The ice pipe is edited almost entirely from the viewport: drag its route, its length arrow, its elevator heights, and click the flow arrow to reverse it.

## Handles

Hover a handle to highlight it and read its tooltip, then drag it. The value shows while you drag, and the model follows. One drag is one undo step.

| While dragging | Effect |
|---|---|
| Shift | Fine movement |
| Ctrl | Snapping off (or on, when it is off) |
| Esc | Cancel and restore the old values |
| Double-click | Type the number |

The **Handles** menu above the viewport has: show guides, show handles, only those of the selected node, snapping, size, opacity, and which findings to show.

A handle whose parameter is driven by a wire or an expression changes the value at the source, when there is exactly one it can change. Otherwise it is drawn disabled and its tooltip says why. Handles of a nested asset work from the top level, also while the asset is collapsed. They change that instance's inputs where the asset exposes them.

### Make a handle with nodes

1. Add **Interaction / Handles > Axis Handle** and set its position and axis.
2. In Parameters, choose **Bind parameter**, select the node to control and pick its parameter from the list. You can also right-click a parameter and choose **Bind … to this**.
3. Set snap, minimum and maximum. **Mapping** converts between the drag and the value: scale, offset, invert, quantize, remap, logarithmic, or an expression.
4. Wire the handle into **Handle Output** (or Merge) with your geometry, so that it is part of the output.

Bindings use node IDs, so renaming a node or a parameter's label does not break them.

## Spline edit mode

Select a Curve node, or an asset with an editable route, put the pointer over the viewport and press **Tab** (or click **Edit Spline**). **Create Spline** draws a new curve: click to place points, **Enter** to finish, **Esc** to cancel.

Points are numbered from 0. The start is green, the end orange, invalid points red, and the start and end also have their own shapes. Points on the same spot are fanned out with leader lines.

| Key | Does |
|---|---|
| E | Extrude from the end (or from the start, before point 0) |
| G, R, S | Move, rotate, scale |
| X, Y, Z during an operation | Keep to that axis; with Shift, keep to the plane without it |
| Digits, `-`, `.`, Backspace | Type the distance |
| Enter or click / Esc or right-click | Apply / cancel and restore exactly |
| W | Insert a point after the active one |
| X or Delete, Ctrl X | Delete points, dissolve redundant ones |
| A, Alt A, B, Shift click | Select all, none, box, add to the selection |
| M | Points, segments, whole spline |
| D, P | Draw more points, next construction plane |
| Shift R, Alt C | Reverse, close or open |
| Alt Z, F | See through blocks, look at the active point |

So `E X 28 Enter`, `E Z 11 Enter`, `E Y 10 Enter`, `E Z -16 Enter` lays out a whole pipe. Right-click a point or a segment for the rest: midpoint, subdivide, exact length, align. The plus signs at the ends and on each segment add a point there; drag one to add and place it in one go. These keys can be changed with the others in the key map.

**Add point** in Parameters starts at the coordinates of the last point, and **Insert after** at those of the point before it. The menu beside it offers the midpoint, continuing the previous direction, or the viewport cursor. A new point on top of its neighbour is not reported until you do something else.

**Routing** on the Curve node decides what a move may do:

| Routing | Meaning |
|---|---|
| Free | Anywhere |
| Grid | Whole snap steps |
| Orthogonal, Horizontal, Orthogonal 3D | Right angles only |

**Diagonal moves** says what happens when a move would break a right angle: refuse it, move the neighbours along, insert a bend, or only warn.

## Findings

The list below the viewport shows errors, warnings and notes, each with what is wrong, where, and what to do. **Focus** looks at the place, **Select** opens the points, and **Suggest fix** previews a correction, which is applied only when you say so and is one undo step. Script errors are kept apart under **Developer details**.

An error does not take the model away. The last valid preview stays, dimmed when it is out of date, and the curve and its handles stay editable. While there is an error, placing, baking and exporting are refused with the reason. A **Validation Gate** node can hold geometry back in the same way inside a graph.

## In Python

A Python node declares guides, handles and findings; it does not handle the mouse. The script runs when its inputs change, never per frame or per mouse event, in the same sandbox as before.

```python
# @param length int "Length" 16 4 256
total = curve1.length
path = curve1.trim(0, length)
for x, y, z in path.cells:
    geo.set(x, y, z, "packed_ice")

guides.arrow(path.points[0], path.points[1], color="#4DF0A0", label="Flow")
handles.curve("route", curve=curve1, spline_type="orthogonal", snap=1)
handles.axis("length", along=curve1, position=path.at(path.length), parameter="length", minimum=4, maximum=256)
validation.curve(path, checks=["duplicates", "retrace", "overlap"], clearance=2)
validation.require(total >= 4, "too_short", "The route is too short", points=[0], suggestion="Drag the last point away.")
```

All arguments are in the [Python reference](../reference/python-handles.md).
