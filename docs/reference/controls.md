# Keyboard and mouse reference

Everything here applies in **editor mode** (F6) unless noted. Shortcuts do not fire while you type in a text field, while a
menu is open, or while you fly (right mouse held). `Ctrl` also means `Cmd` on macOS. The editor toggle can be rebound
under *Controls → Key Binds → Vitruvius*. With Liskov 0.3 or newer every editor key below can be rebound in Liskov's
Shortcuts window (tab *Vitruvius*); with an older Liskov they are fixed.

## Mode & Suite Integration

| Key | Action |
|---|---|
| `F6` | Enter or leave editor mode. |
| `Tab` | Hide or show all editor windows. |
| `T` / `/` | Open the in-editor Chat window (typing `/` starts a command). Press `Esc` inside Chat to close it and return to editor shortcuts. |
| `Esc` | Closes Chat window or cancels a running gesture (never opens the pause menu in editor mode). |
| `Ctrl` `Shift` `A` | Show or hide the asset browser (drag a tile into the view to place it). |
| `F3` | Search every editor command (type, `Up`/`Down`, `Enter`). In editor mode F3 no longer opens the debug screen; leave the editor (F6) for that. |
| `N` | Show or hide the Properties window (Blender's sidebar). |
| `Ctrl` `Space` | Show only the window under the pointer; again for all. Over the 3D view it hides every window. |
| `F8` | Toggle [Liskov](https://github.com/GermanCGArtist/Liskov) File Explorer. |
| `Ctrl+P` | Open the unified Liskov Command Palette (`Up`/`Down`, `Enter`, `Esc`). |

## Camera

| Input | Action |
|---|---|
| Middle drag | Orbit. |
| `Shift` + middle drag | Pan. |
| Wheel | Zoom toward the cursor. |
| Hold right mouse | Fly. The cursor is hidden. |
| `W` `A` `S` `D` | Move while flying. |
| `E` / `Q` | Up / down while flying. |
| `Shift` while flying | About 3× faster. |
| Wheel while flying | Change fly speed. |
| `F` or numpad `.` | Frame the selection. |
| `Home` | Frame everything. |
| Numpad `1` / `Ctrl` numpad `1` | Front view (looking north) / back view. |
| Numpad `3` / `Ctrl` numpad `3` | Right view (looking west) / left view. |
| Numpad `7` / `Ctrl` numpad `7` | Top view / bottom view. |
| Numpad `9` | The opposite side of the current view. |
| Numpad `5` | Perspective or orthographic. |
| Numpad `4` `6` `8` `2` | Orbit in 15° steps. |
| `` ` `` | View pie: the six sides, frame selected, perspective/orthographic. |
| Right click, no drag | Context menu. |
| `Shift` + right click | Put the 3D cursor on the surface under the pointer. |
| `Shift` `S` | Snap pie (3D cursor and selection). |

## Litematica layers

| Input | Action |
|---|---|
| `Alt` `Q` | Layer pie: all, single layer, range, all above, all below, next axis, to the 3D cursor, range of the selection. |
| `]` / `[` | Move the shown layers up / down (from *All*, starts a single layer at the 3D cursor or the view centre). |
| `Ctrl` + wheel | The same, with the mouse wheel. |
| `Shift` `]` | Put the layer on the 3D cursor. |
| `Shift` `[` | Show the layer range of the selection. |
| `Shift` `Alt` `Q` | Show all layers again. |

## Selection

| Input | Action |
|---|---|
| Left click | Select the object under the cursor. Click empty space to deselect. |
| `Shift` + click | Add to or remove from the selection. |
| `Alt` + click | Cycle through objects under the cursor. |
| `B` | Box select (then drag a rectangle). Plain replaces the selection, `Shift` adds, `Ctrl` subtracts. |
| `A` | Select all. |
| `Alt` `A` | Select none. |
| `Shift` `A` | Open the Add menu (schematic, shape, assembly, folder, empty, ...). |
| `Shift` `G` | Select grouped: same schematic file, same parent, same type, or instances of the same folder. |
| `M` | Move the selection to a project or folder (a menu of all of them). |

## Transform

| Input | Action |
|---|---|
| Drag the gizmo arrows | Move along an axis or plane. |
| Drag the gizmo ring | Rotate in 90° steps. |
| `G` | Start a typed move. |
| `R` | Start a typed rotation. |
| `Ctrl` `M` | Mirror X. |
| `W` | Select tool. |
| `Ctrl` while dragging | Invert Snap for this drag. |
| A digit while dragging | Hands over to a typed move on that axis. |
| `Shift` `D` | Duplicate (with a typed offset). |
| `Alt` `D` | Linked duplicate (with a typed offset). |
| `Alt` `G` | Clear location: onto the origin of the parent empty, assembly or instance. |
| `Alt` `R` | Clear rotation and mirror. |
| `Alt` `L` / `Shift` `Alt` `L` | Lock / unlock moving and turning. |
| `Shift` `P` | Parent the selection to the active empty, folder or assembly. |
| `Alt` `P` | Clear parent (one level up, keeping the place). |

While a typed transform is running:

| Key | Action |
|---|---|
| `X` `Y` `Z` | Choose the axis. Holding `Shift` with the axis key changes the axis choice (as in Blender); the HUD shows the result. |
| `0`–`9`, numpad | Type the value. |
| `-` | Negate. |
| `Backspace` | Delete the last digit. |
| `,` `Tab` `Space` | Next field. |
| `Enter` | Commit. |
| `Esc` or right click | Cancel. |

## Editing

| Key | Action |
|---|---|
| `Ctrl` `Z` | Undo. |
| `Ctrl` `Shift` `Z` or `Ctrl` `Y` | Redo. |
| `Ctrl` `S` | Save all open projects. |
| `Ctrl` `G` | Create assembly from selection. |
| `X` or `Delete` | Delete the selection. |
| `F2` | Rename. |
| `H` | Hide or show the selection. |
| `Alt` `H` | Show everything hidden. |
| Numpad `/` | Enter or leave local view. |
| `PgUp` / `PgDn` | Bring forward / send backward (front order). |
| `Shift` `PgUp` / `Shift` `PgDn` | Bring to front / send to back. |

## Scene window

| Key | Action |
|---|---|
| `Ctrl` `F` | Focus the filter field. |
| Arrow keys | Move the selection (the window must have focus). |
| Left / Right | Collapse / expand a folder. |
| `Space` | Toggle visibility. |
| `Enter` | Frame the object. |
| Double-click a name | Rename. |

## Litematica screens (no editor needed)

| Input | Where | Action |
|---|---|---|
| `Ctrl` / `Shift` click | Placement list | Multi-select / range. |
| `Shift` + **Delete** | Placement list folder | Delete a folder. |
| Right click | Placement list | Pick a color. |

## Workbench viewport

Handles and spline edit mode have their own keys: see [Handles, spline editing and checks](../user-guide/viewport-handles.md#spline-edit-mode). They apply only while the pointer is over the Workbench viewport.
