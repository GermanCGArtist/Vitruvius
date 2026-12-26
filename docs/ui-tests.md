# Running the editor UI tests

The test driver runs in the Vitruvius mod when enabled at launch. It reads the bounds of controls drawn by the production editor and sends pointer movements, clicks, text, and key presses through Dear ImGui's input queue. It requires a graphical Minecraft client and exercises the editor widgets from ImGui onward.

The local suite runs 200 name variations through ten workflows, for 2,000 cases. It checks creation by mouse, Enter, and keypad Enter, cancellation by mouse and Escape, blank-name rejection by mouse and Enter, inline rename, filter and clear, and reopening a project. The checks read the open scene, selection, and saved project file. The sharing suite starts a disposable Fabric server and two clients. One renames a project and clicks Share. The second finds and opens it from the shared project list.

Build the mod with `build.bat`. With Deming and compatible local mod JARs available, run the launcher from PowerShell.

```powershell
./tools-dev/run-ui-tests.ps1 -Deming <deming.exe> -Vitruvius <vitruvius.jar> `
    -Liskov <liskov.jar> -FabricApi <fabric-api.jar>
```

Add `-Suite Share` for the two-client sharing check, or `-Limit 10` for one pass through the local workflows. Keep the client windows open and avoid interacting with them during the run. The launcher prints the disposable profile directory under `tmp/ui-tests`. Each successful local case logs `VITUI OK` with its case number and name. `VITUI PASS local 2000/2000` marks the full local run. A failure logs the case and the failed assertion or timed-out step.

The default **Standalone** profile uses only Vitruvius, Liskov and Fabric API. Run the same suite separately with
`-Profile Compatibility -Malilib <malilib.jar> -Litematica <litematica.jar>` to cover the optional integration.

Use `-Suite Workspaces -Screenshots` to click through the six workspace tabs and capture their reference images in the
client profile's `screenshots` folder. Choose a window size with `-Width` and `-Height` and choose the renderer with
`-Backend opengl` or `-Backend vulkan`. Use `-UiScale 1.25` for increased Liskov scaling. Keep the graphical test
client on an unobstructed display during screenshot runs. Check the game log for the backend and verify the actual
pixel dimensions in the image.

Use `-Suite Advanced` for overlapping projects, selection scope, placement on inactive geometry, an unsaved Assembly
graph, and Planning and Verify fixtures. Use `-Suite Recovery` to dock a panel, restart the same disposable client profile,
then exercise reset and restore through the Windows menu.

Use `-Suite Splines` for the Workbench viewport: it lays out an ice pipe with the keyboard, drags the gizmo and the handles,
checks cancel, undo, nesting, saving, validation and placement in the world, and logs the time the overlay takes per frame.
A failed check is logged as `VITUI WRONG` and the run goes on; the last step fails if there was one.

## Redesign verification

The offline build and all 924 unit tests passed. The ten-case Local smoke passed in standalone mode and again
with Litematica 0.29.1 and malilib 0.30.2. The workspace smoke captured all six workspaces in these configurations.

| Resolution | Liskov scale | Renderer |
| --- | --- | --- |
| 1280 × 720 | 1.0 | OpenGL |
| 1920 × 1080 | 1.25 | OpenGL |
| 1920 × 1080 | 1.25 | Vulkan |

Recovery passed in two successive Minecraft clients using Liskov 0.4.4. The second client restored the Outliner dock
and its right-side bounds, then reset and restored them through the Windows menu. The standalone Advanced smoke passed scoped selection,
inactive-geometry picking and snapping, interactive placement and undo, and reversed-stair accounting. The expanded
Advanced smoke also passed with Litematica and malilib, including unloaded material totals and unsaved Assembly
graph and preview preservation.

The available displays are both 1920 × 1080, so visual review at 1440p and 4K remains open. The full 2,000-case name
run and the two-client sharing suite were outside this smoke run.
