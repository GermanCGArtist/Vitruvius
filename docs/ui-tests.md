# Running the editor UI tests

The test driver runs in the Vitruvius mod when enabled at launch. It reads the bounds of controls drawn by the production editor and sends pointer movements, clicks, text, and key presses through Dear ImGui's input queue. It requires a graphical Minecraft client and exercises the editor widgets from ImGui onward.

The local suite runs 200 name variations through ten workflows, for 2,000 cases. It checks creation by mouse, Enter, and keypad Enter, cancellation by mouse and Escape, blank-name rejection by mouse and Enter, inline rename, filter and clear, and reopening a project. The checks read the open scene, selection, and saved project file. The sharing suite starts a disposable Fabric server and two clients. One renames a project and clicks Share. The second finds and opens it from the shared project list.

Build the mod with `build.bat`. With Deming and compatible local mod JARs available, run the launcher from PowerShell.

```powershell
./tools-dev/run-ui-tests.ps1 -Deming <deming.exe> -Vitruvius <vitruvius.jar> `
    -Liskov <liskov.jar> -FabricApi <fabric-api.jar> -Malilib <malilib.jar> `
    -Litematica <litematica.jar>
```

Add `-Suite Share` for the two-client sharing check, or `-Limit 10` for one pass through the local workflows. Keep the client windows open and avoid interacting with them during the run. The launcher prints the disposable profile directory under `tmp/ui-tests`. Each successful local case logs `VITUI OK` with its case number and name. `VITUI PASS local 2000/2000` marks the full local run. A failure logs the case and the failed assertion or timed-out step.
