# Vitruvius

A client-side Fabric mod that turns [Litematica](https://modrinth.com/mod/litematica) into a scene editor for
schematic builds. Place, move, rotate, mirror, array, trim and group schematics in a Blender-style 3D editor, share
whole projects on a server (through Liskov), and generate shapes from blocks, all on top of Litematica's own placements.

> **Naming.** The repository is called Vitruvius. The mod itself is still named **Vitruvius**, with the mod id
> `vitruvius` and the Java package `dev.vitruvius`. The mod id is kept on purpose so that mods built against it
> (Heavymatica) keep working.
>
> **Status.** This is the **2.0 line, currently alpha** (`2.0.0-alpha.46+`, Minecraft 26.3, powered by [Liskov](https://github.com/GermanCGArtist/Liskov)).

## What it does

| Feature | Summary | Guide |
|---|---|---|
| **Editor (2.0)** | Press **F6** for an editor mode with a free camera, a scene tree, a Properties window, a move/rotate gizmo, a top-down map, undo/redo and context menus. | [Editor guide](docs/user-guide/editor.md) |
| **Projects and assemblies (2.0)** | A project is a folder with a scene graph, like a `.blend` file. Assemblies (`.lasm`) group objects and can be linked into other projects. | [Editor guide](docs/user-guide/editor.md#projects) |
| **Assembly Workbench** | Build procedural assemblies in a solid viewport with wired nodes, nested assemblies, block painting and schematic baking. | [Workbench guide](docs/user-guide/assembly-workbench.md) · [Clickable shelf example](docs/prototypes/assembly-workbench.html) |
| **Front order and Boolean (2.0)** | Overlapping objects are trimmed by priority. A Boolean modifier cuts one object with another. Results are real `.litematic` files, so the material list and printers see them. | [Editor guide](docs/user-guide/editor.md#overlaps-front-order-and-booleans) |
| **Outliner (2.0)** | Project tabs, views (active project, selection, visible), filter tags like `t:instance` or `p:castle`, collapse or expand all, a lock column. | [Editor guide](docs/user-guide/editor.md#scene-window) |
| **Planning (2.0)** | What a project, folder or selection needs, in items, stacks and shulker boxes, only what is not built yet if you like, with ticks and an Excel export. | [Editor guide](docs/user-guide/editor.md#planning-what-a-build-needs) |
| **Asset browser (2.0)** | Thumbnails of every schematic, search, a 3D preview, and drag and drop into the scene. | [Editor guide](docs/user-guide/editor.md#asset-browser) |
| **Capture (2.0)** | Litematica's area selection as a scene object: boxes you edit with handles, saved as `.litematic` (and optionally put in place of the capture). | [Editor guide](docs/user-guide/editor.md#capturing-saving-schematics) |
| **Litematica layers (2.0)** | Litematica's render layers (single, range, above, below) from a bar, a pie or `[` `]`, with the visible slab drawn in the view. | [Editor guide](docs/user-guide/editor.md#litematicas-render-layers) |
| **Blender views and menus (2.0)** | Numpad views with orthographic projection, view and snap pie menus, F3 command search, Blender keys (M, Shift G, N, Ctrl Space). | [Editor guide](docs/user-guide/editor.md#views-pies-and-search) |
| **Empties, instances, locks (2.0)** | Parent objects to empties, drag a folder into the view as a live instance, lock axes against accidental moves, place things at a 3D cursor. | [Editor guide](docs/user-guide/editor.md#empties-and-parenting) |
| **Arrays** | Repeat any object or assembly along X, Y and Z with a stack of Blender-style Array modifiers, with a live preview. | [Editor guide](docs/user-guide/editor.md) |
| **Shape generator** | Builds boxes, spheres, domes, cylinders, arches, grids, drawn 2D shapes and more from blocks (with patterns), live in the editor. | [Shape generator](docs/user-guide/shape-generator.md) |
| **Placement folders** | Nested, colored folders in Litematica's placement list, with multi-select and drag and drop. | [Placement folders](docs/user-guide/placement-folders.md) |
| **Sharing (2.0)** | Share a project on a server's Liskov drive; several players edit it at once, changes are merged per object. | [Editor guide](docs/user-guide/editor.md#sharing-on-a-server) |
| **API for other mods** | Add your own list entries, folder actions, Shape generator outputs, and (2.0) full scene object types. | [API reference](docs/reference/api.md) |

Litematica stays the backend. Every object the editor manages ends up as an ordinary Litematica placement, so
rendering, printing, the verifier and the material list work as usual.

## Requirements

- Minecraft **26.3** (this branch; see [Branches](#branches)), Java **25**
- [Fabric Loader](https://fabricmc.net/) 0.19.3 or newer and Fabric API
- [Litematica](https://modrinth.com/mod/litematica) 0.29.x and malilib 0.30.x
- **Liskov** 0.2.3+mc26.3 or newer (the shared ImGui host and the Drives filesystem: `liskov-<version>+mc26.3.jar`); 0.3.1
  or newer to rebind the editor keys in Liskov's Shortcuts window

The mod is client-side only.

### Files (Liskov)

Projects and schematics live in Liskov's local drive: `<game>/liskov/local/schematics/` (projects in
`Projects/<name>/project.vproj`), and Vitruvius's settings in `<game>/liskov/local/vitruvius/config/`. Liskov points
Litematica at the same schematics folder, and its Explorer (**F8**) has **Open in Vitruvius** on `.vproj` files.

The first time the game starts with Liskov, it **copies** the old `<game>/schematics/` and `config/vitruvius/` into
those folders (each `project.json` becomes `project.vproj`) and writes `<game>/liskov/.migrated`. The old folders are
left untouched as a backup and are not read any more. Older projects that still hold a `project.json` open fine, links
to `.../project.json` keep working, and the first save writes `project.vproj` (the old file goes to the project's
`.trash/`).

Every **Ctrl S** also records a version of each open project in Liskov (autosaves too, pruned by Liskov). Select a
project's `project.vproj` in the Explorer to see them; restoring one there reloads the project in the editor (its undo
history starts over).

## Install

Download a pre-release jar from the [releases](https://github.com/GermanCGArtist/Vitruvius/releases), or build it
yourself (see [Build](#build)) and take `build/libs/vitruvius-<version>+mc26.3.jar`. Put it into your `mods` folder,
next to Liskov, Litematica, malilib and Fabric API.

> Do not run 1.x and 2.0 together. They are the same mod id.

## Quick start

1. Join a world with Litematica and load a schematic as a placement (`M` → **Load schematics**).
2. Press **F6**. The mouse is released, the editor windows appear, and the camera detaches from your player.
3. Your existing placements are listed under **Loose** in the Scene window. To keep a build, create a project
   (**New project** at the bottom of the Scene window) and drag objects into it.
4. Click an object, drag the gizmo arrows to move it, or press `G`, `X`, `5`, `Enter` to move it 5 blocks along X.
5. Select the object and add an **Array** in the Properties window to repeat it.
6. **Ctrl S** saves all open projects. **F6** leaves the editor.

Without pressing F6 you still get folders and colours in Litematica's placement list.

## Documentation

All documentation is in [`docs/`](docs/README.md):

- [Editor guide](docs/user-guide/editor.md): the 2.0 editor, projects, assemblies, modifiers, exports, sharing
- [Shape generator](docs/user-guide/shape-generator.md)
- [Placement folders](docs/user-guide/placement-folders.md): folders and colours in Litematica's placement list
- [Keyboard and mouse reference](docs/reference/controls.md)
- [File formats and config files](docs/reference/file-formats.md)
- [API for other mods](docs/reference/api.md) and [API v2 (scene objects)](docs/editor-2.0/API-v2.md)
- [Development guide](docs/development.md): build, architecture, tests, porting
- [Design notes](docs/editor-2.0/DECISIONS.md) and [architecture](docs/editor-2.0/EDITOR-2.0.md)

## Branches

One branch per Minecraft version is the project's convention, and `main` follows the newest one that is developed.

| Minecraft | Litematica | malilib | State in this repository |
|---|---|---|---|
| 26.3 | 0.29.x | 0.30.x | `main` and `26.3` (alpha; OpenGL and Vulkan) |
| 26.1.1 | 0.27.x | 0.28.x | `26.1.1` (alpha.17) |

## Build

Needs **JDK 25**.

```bash
./gradlew build          # Linux, macOS, Git Bash
build.bat                # Windows (uses a portable JDK from tools/ if present)
./gradlew test           # unit tests only
```

The jar lands in `build/libs/`. Litematica and malilib are fetched from Modrinth's Maven and used for compiling only.
See the [development guide](docs/development.md) for details.

## Known limitations (alpha)

- Sharing is checked by an automated two-player run on a real server (share, access, merges both ways, simultaneous
  edits), not yet by people playing on one.
- If a schematic file is edited on disk while Litematica holds a copy, Litematica shows the old copy until it reloads it.
- Most in-game behaviour is checked by hand in the game, not by automated tests.

## License

[MIT](LICENSE)
