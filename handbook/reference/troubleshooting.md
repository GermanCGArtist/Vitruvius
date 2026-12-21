# Troubleshooting

| Symptom | Check |
|---|---|
| Editor shortcuts do nothing | Close Chat or menus, release right mouse, and confirm F6 editor mode. Check Liskov Shortcuts for rebound keys. |
| A shape does not generate | Check the block names and states. Verify dimensions are within 1–256 and inspect Outline and Fill. |
| Shape looks solid when it should be hollow | Clear Fill and reduce Thickness. Inspect a middle layer. |
| A scene object is grey with MOD | Its owning mod or registered type is unavailable. Restore the matching mod to use its data again. |
| A linked assembly is missing | Check the path relative to the linking project and confirm the linked files were copied with it. |
| A Python node fails | Click the status error to locate the line. Check supported syntax, block names and the step limit. |
| MCP client cannot connect | Load a world, check Window → MCP server (AI clients), confirm the port and compare the client's URL. Check JVM overrides. |
| Script changes fail | Read the reported line, inspect node types and socket names, then retry. The failed script leaves the graph unchanged. |
| A legacy array appears as many objects | Migration does not read arrays.json. Recreate an Array modifier if needed. |
| Preview shows the wrong result | Trace the displayed node and Assembly Output separately. Inspect bounds and errors in preview. |

Keep a copy of a project before manual changes. Its .cache directory can be rebuilt, while .trash contains files retained for undo.

[Controls](controls.md) · [Settings](settings.md) · [Migration](migration.md) · [MCP](mcp.md)
