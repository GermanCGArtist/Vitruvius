# Highway corridors and component groups

Use the paired scripts and compiled assemblies in [highway](../highway). Place `highway_alignment_hda.lasm` for the whole corridor or wire the roadway, trench, bridge and tunnel modules separately. Open a VGS source to edit its Python stages. The generator in `tools-dev/highway_assets.py` writes all five VGS files.

## F6 verification checklist

1. Place an alignment in a test project. Draw two perpendicular spans longer than 96 blocks with the orthogonal tool. Try steps of 1, 8 and 16. Finish the edit and check station ticks, mode colors and the elevation strip.
2. Open Profile, refresh with the route loaded, save, reopen and compare the terrain. Move to unloaded chunks and check the warning. Select a mode and style, drag across stations, change the deck offset and test Reset Overrides and Auto-Grade.
3. Check all road profiles and both dual-carriageway widths. Inspect the inner and outer corners, stripes, pier footings and portal entrances. Try custom geometry with a bundled relative .litematic path.
4. Cycle Cutaway_Mode through ON, CUTAWAY_ONLY, WIREFRAME and OFF. Inspect DIG, CLEAR, FILL and PROTECT, then promote the regions once in a scratch project. Check the positions against the preview.
5. In a collection containing linked assets and ordinary schematics, enable material grouping on a schematic and try a block glob, Y range and box. Use Components or search for `c:Roadway`. Toggle the collection eye, Alt-click Solo, then show a child locally. Compare the overlay, Easy-Place, diff and exported blocks. Verify undo and reopen.
6. On a long corridor change a short override. Check that distant parts keep their placement IDs. Profile a 500-part collection while toggling the eye and check GPU uploads, frame time and evaluation counts.

These are manual checks. Automated tests do not exercise a running Minecraft client, the GPU driver or multi-client Liskov synchronization.

## File guide

| Files | Change |
| --- | --- |
| `TerrainProfile.java`, `WorldTerrainSampler.java` | Compressed local terrain columns, loaded status, stats and client sampling. |
| `AlignmentData.java`, `Curve.java`, `AlignmentChunker.java`, `LasmCache.java` | Optional curve data, grades, zone classification, station ownership and cached linked parts. |
| `GraphEvaluator.java`, `PythonTerrain.java`, `PythonNode.java`, `PythonCompletion.java` | Evaluation budgets, role compaction and Python bindings, help and completion. |
| `SceneOutput.java`, `WorkbenchFiles.java`, `ProceduralAssets.java`, `WorkbenchCli.java` | Component outputs, custom schematic inputs, earthworks promotion, cutaway and script validation. |
| `WorldCurveEditor.java`, `WorldHandleEditor.java`, `RouteValidator.java`, `AlignmentProfilePanel.java` | In-world routing, drag and offset controls, guide rendering, closed-curve checks and profile edits. |
| `ComponentGroups.java`, `Node.java`, `ObjectNode.java`, `EditComponents.java`, `MaterialParts.java` | Path inheritance, saved rules, undo and cached material groups. Folder and assembly nodes inherit the base node settings. |
| `SceneWindow.java`, `PropertiesWindow.java`, `ComponentPanel.java` | Outliner modes, component search, row actions, rule editor and asset controls. |
| `EditorSession.java`, `EditorExports.java`, `AssemblyBounds.java`, `BakeParts.java`, `MaskPlan.java`, `ObjectTypes.java` | Resolve grouped files and apply visibility or export choices to scene operations. |
| `PlacementPort.java`, `VitruviusPlacementPort.java`, `ReconcileCore.java`, `LiveScene.java` | Per-placement component flags and filtered block queries. |
| `SectionMeshBuilder.java`, `SectionMeshCache.java`, `VitruviusWorldRenderer.java` | Separate component buffers and skip hidden draws. |
| `TerrainProfileTest.java`, `AlignmentDataTest.java`, `AlignmentChunkerTest.java`, `RegionCompactionTest.java`, `PythonTerrainTest.java` | Snapshot, route, chunk boundary, role and scripting tests. |
| `ComponentGroupsTest.java`, `LiveSceneTest.java`, `CurveOverrideAndWorldMathTest.java`, `HighwayToolkitAssetsTest.java` | Component inheritance, mesh retention, editing math, road widths, corners and a synthetic 1,000-station route. |
| `highway/highway_{alignment,roadway,trench,tunnel,bridge}_hda.{vgs,lasm}`, `tools-dev/highway_assets.py` | Modular corridor sources, compiled assets and generator. |
| `dam_generator_hda.{vgs,lasm}` | Native embankment groups and increased height and length caps. |
| `water_pipeline_hda.{vgs,lasm}`, `shulker_box_{loader,station,unloader}_hda.{vgs,lasm}` | Existing workspace pipeline and shulker assets included in the release commit. |
| `brutalist_bot_base_hda.vgs`, `manhattan_bot_base.vgs`, `manhattan_bot_base_stilts.vgs`, `Box.heavymatic`, `make_heavymatic.py` | Existing base designs, region example and box script. |
| `gradle.properties`, `docs/highway-phase-1.md` | Release version and this guide. |
