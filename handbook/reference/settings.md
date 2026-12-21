# Settings and files

With Liskov, the game directory is the base for these paths. Close the game before editing configuration files manually and keep a backup.

| Location | Purpose |
|---|---|
| `liskov/local/schematics/` | Schematics and project folders |
| `liskov/local/schematics/Projects/<name>/project.vproj` | Project scene graph |
| `liskov/local/schematics/exports/` | Editor exports |
| `liskov/local/heavymatica/` | Heavymatica presets, placements and exports |
| `liskov/local/vitruvius/config/shapes.json` | Last shape settings and save folder |
| `liskov/local/vitruvius/config/editor-session.json` | Open projects and per-world migration state |
| `liskov/local/vitruvius/config/editor-ui.properties` | Snap, pivot and UI hints |
| `liskov/local/vitruvius/config/mcp.properties` | MCP server settings |
| `liskov/local/vitruvius/config/editor-loose/<world>.lasm` | Migrated loose objects |

A project also contains files/, .cache/derived/ and .trash/. The cache can be rebuilt. The mod retains removed files in .trash for undo and does not automatically delete them. Keep project files and linked assemblies together when backing up.

MCP settings are enabled=true and port=25595 by default in the source guide. JVM options -Dvitruvius.mcp=false and -Dvitruvius.mcp.port=26000 override the file. Toggle the server from Window → MCP server (AI clients) in F6.

For a UI reset, remove editor-ui.properties after saving a copy. This resets UI state. Consult [migration](migration.md) before modifying legacy folders.

[Source file formats](https://github.com/GermanCGArtist/Vitruvius/blob/docs/handbook-masterplan/docs/reference/file-formats.md)
