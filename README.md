# Vitruvius

A standalone client-side Fabric 3D scene editor, persistent-VBO schematic renderer, and **built-in Heavymatica** suite for Minecraft **26.3** (OpenGL and Vulkan). Place, move, rotate, mirror, array, trim, group, and verify `.litematic` builds in a Blender-style 3D editor, share whole projects on a server (through Liskov), generate parametric shapes, and manage dig/clear/flood/fill/protect/stairs terrain cutaways — **all with Vitruvius's own rendering engine; Litematica and malilib are retired and no longer required.**

> **Status.** This is the **2.0 line, currently alpha** (`2.0.0-alpha.78+`, Minecraft 26.3, powered by [Liskov](https://github.com/GermanCGArtist/Liskov)). Mod id: `vitruvius`, package: `dev.vitruvius` (`provides: ["heavymatica"]`).

## Builder’s handbook

**[Start here](handbook/start.md)** · [Workbench Academy](handbook/academy.md) · [61 operations](handbook/reference/operations.md) · [27 example scripts](handbook/examples/README.md) · [Controls](handbook/reference/controls.md)

| I want to… | Read |
|---|---|
| Build a schematic or plan a large project | [Editor](handbook/field/editor.md) · [Materials](handbook/field/planning.md) · [Sharing](handbook/field/collaboration.md) |
| Excavate or design a shape | [Heavymatica](handbook/field/heavymatica.md) · [Shapes](handbook/reference/shapes.md) |
| Learn the Workbench | [First three lessons](handbook/academy.md) · [Beginner](handbook/course/beginner.md) · [Intermediate](handbook/course/intermediate.md) · [Advanced](handbook/course/advanced.md) · [Expert](handbook/course/expert.md) |
| Find an answer quickly | [Cookbook](handbook/field/cookbook.md) · [Migration](handbook/reference/migration.md) · [Troubleshooting](handbook/reference/troubleshooting.md) |
| Automate a build | [Python](handbook/reference/python.md) · [MCP](handbook/reference/mcp.md) · [Mod API](handbook/reference/api.md) |

On this development branch use **Editor → Quick guide → Open handbook** to search offline. In the Workbench select a node and choose **Node help**. Save your work before opening **File → Handbook examples**. Read the script before pressing **Run script**.

[Desktop preview](docs/agents/handbook-preview.jpg) · [Dark theme](docs/agents/handbook-node.jpg) · [Mobile preview](docs/agents/handbook-mobile.jpg) · [Build and verification](docs/agents/HANDOFF.md)

## What it does

| Feature | Summary | Guide |
|---|---|---|
| **Standalone Renderer (2.0)** | Persistent RenderPearl GPU VBO schematic renderer (OpenGL & Vulkan safe) with translucent holograms, exact non-full-block geometry, world-diff overlays (missing, wrong block, wrong state, extra), easy-place / creative paste, and optional [Distant Horizons](https://modrinth.com/mod/distanthorizons) LOD bridging. | [Editor guide](docs/user-guide/editor.md) |
| **Editor (2.0)** | Press **F6** for an editor mode with a free camera, a scene tree, a Properties window, a move/rotate gizmo, a top-down map, undo/redo and context menus. | [Editor guide](docs/user-guide/editor.md) |
| **Built-in Heavymatica** | Press **H** (or open from Liskov) to manage dig, clear, flood, fill, protect, and stairs area presets, live Sodium + vanilla terrain cutaways, outline/cutaway visibility modes, hazard highlights, and Manhattan / LLM exports. | [Editor guide](docs/user-guide/editor.md) |
| **Projects and assemblies (2.0)** | A project is a folder with a scene graph, like a `.blend` file. Assemblies (`.lasm`) group objects and can be linked into other projects. | [Editor guide](docs/user-guide/editor.md#projects) |
| **Assembly Workbench** | Build procedural assemblies in a solid viewport with wired nodes, nested assemblies, block painting and live schematic evaluation. | [Workbench guide](docs/user-guide/assembly-workbench.md) · [Clickable shelf example](docs/prototypes/assembly-workbench.html) |
| **MCP server for AI** | A built-in Model Context Protocol server: Claude Code or Claude Desktop builds node setups in the Assembly Workbench through tools and graph scripts, and sees its work through rendered previews. | [MCP server](docs/user-guide/mcp-server.md) |
| **Front order and Boolean (2.0)** | Overlapping objects are trimmed by priority. A Boolean modifier cuts one object with another and feeds directly into Vitruvius's live scene engine and `.litematic` exports. | [Editor guide](docs/user-guide/editor.md#overlaps-front-order-and-booleans) |
| **Outliner (2.0)** | Project tabs, views (active project, selection, visible), filter tags like `t:instance` or `p:castle`, collapse or expand all, a lock column. | [Editor guide](docs/user-guide/editor.md#scene-window) |
| **Planning (2.0)** | What a project, folder or selection needs, in items, stacks and shulker boxes, only what is not built yet if you like, with ticks and an Excel export. | [Editor guide](docs/user-guide/editor.md#planning-what-a-build-needs) |
| **Asset browser (2.0)** | Thumbnails of every `.litematic` schematic, search, a 3D preview, and drag and drop into the scene. | [Editor guide](docs/user-guide/editor.md#asset-browser) |
| **Capture (2.0)** | Area selection as a scene object: boxes you edit with handles, saved natively as `.litematic`. | [Editor guide](docs/user-guide/editor.md#capturing-saving-schematics) |
| **Render layers (2.0)** | Native render layers (all, single, range, above, below) via the top layer bar, pie menu, or **Page Up / Page Down** (hold **M** to slide the range), synced when Litematica is present or running completely standalone. | [Editor guide](docs/user-guide/editor.md#litematicas-render-layers) |
| **Blender views and menus (2.0)** | Numpad views with orthographic projection, view and snap pie menus, F3 command search, Blender keys (`G`, `R`, `M`, `Shift G`, `N`, `Ctrl Space`). | [Editor guide](docs/user-guide/editor.md#views-pies-and-search) |
| **Empties, instances, locks (2.0)** | Parent objects to empties, drag a folder into the view as a live instance, lock axes against accidental moves, place things at a 3D cursor. | [Editor guide](docs/user-guide/editor.md#empties-and-parenting) |
| **Arrays** | Repeat any object or assembly along X, Y and Z with a stack of Blender-style Array modifiers, with a live preview. | [Editor guide](docs/user-guide/editor.md) |
| **Shape generator** | Builds boxes, spheres, domes, cylinders, arches, grids, drawn 2D shapes and more from blocks (with patterns), or saves them straight into Heavymatics. | [Shape generator](docs/user-guide/shape-generator.md) |
| **Sharing (2.0)** | Share a project on a server's Liskov drive; several players edit it at once, changes are merged per object. | [Editor guide](docs/user-guide/editor.md#sharing-on-a-server) |
| **API for other mods** | Register custom scene object types and inspect the live scene graph. | [API reference](docs/reference/api.md) |

Vitruvius reads and writes standard `.litematic` files natively and drives rendering, layer slicing, building tools, and Distant Horizons LODs directly without Litematica or malilib.

## Requirements

- Minecraft **26.3** (see [Branches](#branches)), Java **25**
- [Fabric Loader](https://fabricmc.net/) 0.19.3 or newer and Fabric API
- **Liskov** 0.4.0+mc26.3 or newer (the shared ImGui host, shortcut system, and Drives filesystem: `liskov-<version>+mc26.3.jar`)
- *Retired / no longer required:* Litematica, malilib, and standalone Heavymatica (Heavymatica is built directly into Vitruvius)
- *Optional bridges:* [Distant Horizons](https://modrinth.com/mod/distanthorizons), [Manhattan](https://github.com/GermanCGArtist/Manhattan)

The mod is client-side only.

### Files (Liskov)

Projects and schematics live in Liskov's local drive: `<game>/liskov/local/schematics/` (projects in `Projects/<name>/project.vproj`), Heavymatica presets/placements/exports live in `<game>/liskov/local/heavymatica/`, and Vitruvius's settings live in `<game>/liskov/local/vitruvius/config/`.

The first time the game starts with Liskov, it **copies** legacy `<game>/schematics/`, `config/heavymatica/`, and `config/vitruvius/` into Liskov's local drive and keeps the originals untouched as backups. Older projects that still hold a `project.json` open fine, and every **Ctrl S** records a restoreable version in Liskov's Explorer (**F8**).

## Install

Download a pre-release jar from the [releases](https://github.com/GermanCGArtist/Vitruvius/releases), or build it yourself (see [Build](#build)) and take `build/libs/vitruvius-<version>+mc26.3.jar`. Put it into your `mods` folder next to **Liskov** and **Fabric API** (remove any standalone Heavymatica jar — Vitruvius provides it automatically).

> Do not run 1.x and 2.0 together. They share the same mod id (`vitruvius`).

## Quick start

1. Join a world and drop `.litematic` schematics into `<game>/liskov/local/schematics/`.
2. Press **F6** (or **H** for the Heavymatica menu). The mouse is released, the editor windows appear, and the camera detaches from your player in F6 mode.
3. Drag schematics from the Asset Browser into the scene or create a project (**New project** in the Scene window).
4. Click an object, drag the gizmo arrows to move it, or press `G`, `X`, `5`, `Enter` to move it 5 blocks along X. Use **Page Up / Page Down** to step render layers.
5. Select an object and add an **Array** modifier in the Properties window to repeat it, or open **H** to place Heavymatics with terrain cutaway.
6. **Ctrl S** saves all open projects. **F6** returns to gameplay while keeping your rendered hologram and diff overlays live.

## Documentation

Earlier reference material is in [`docs/`](docs/README.md):

- [Editor guide](docs/user-guide/editor.md): the 2.0 editor, projects, assemblies, modifiers, exports, sharing
- [Assembly Workbench](docs/user-guide/assembly-workbench.md) ([Node reference](docs/reference/nodes.md))
- [MCP server and graph scripts](docs/user-guide/mcp-server.md)
- [Shape generator](docs/user-guide/shape-generator.md)
- [Keyboard and mouse reference](docs/reference/controls.md)
- [File formats and config files](docs/reference/file-formats.md)
- [API for other mods](docs/reference/api.md) and [API v2 (scene objects)](docs/editor-2.0/API-v2.md)
- [Development guide](docs/development.md): build, architecture, tests, porting
- [Design notes](docs/editor-2.0/DECISIONS.md) and [architecture](docs/editor-2.0/EDITOR-2.0.md)

## Branches

One branch per Minecraft version is the project's convention, and `main` follows the newest one that is developed.

| Minecraft | Renderer & Stack | State in this repository |
|---|---|---|
| 26.3 | Standalone persistent-VBO renderer + Liskov 0.4 + built-in Heavymatica | `main` and `26.3` (alpha; OpenGL and Vulkan) |
| 26.1.1 | Legacy Litematica 0.27.x / malilib 0.28.x | `26.1.1` (alpha.17) |

## Build

Needs **JDK 25**.

```bash
./gradlew build          # Linux, macOS, Git Bash
build.bat                # Windows (uses a portable JDK from tools/ if present)
./gradlew test           # unit tests only
```

The jar lands in `build/libs/`. Legacy Litematica/malilib jars from Modrinth's Maven are used only at compile time for optional bridge compatibility. See the [development guide](docs/development.md) for details.

## License

[MIT](LICENSE)
