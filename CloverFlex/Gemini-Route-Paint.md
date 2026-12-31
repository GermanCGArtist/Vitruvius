# Gemini implementation brief — Vitruvius route painting and elevation

Implement a reusable Blender-style weight painting tool in Vitruvius and wire it into the CloverFlex highway HDA as the first working asset. Deliver working code, tests, and an in-game demonstration. Preserve the approved tunnel design. Keep all edits procedural and undoable. Do not bake blocks into the user's world, overwrite unrelated work, or publish changes.

## 1. Inspect and reproduce first

Work in F:/workflow/Vitruvius. Read repository instructions and inspect the current branch and user changes. Trace the editor selection, viewport picking, undo stack, instance overrides, graph evaluation, preview cache, terrain capture, Heavymatic regions, and save/load paths before changing them.

Start with src/main/java/dev/vitruvius/editor/workbench/{AlignmentData,TerrainProfile,PythonTerrain,PythonNode,SceneOutput}.java and the corresponding tests. AlignmentData already has stations, SegmentOverride, thresholds, minimum runs, abutments and portals. Extend these where appropriate. Check whether CloverFlex actually consumes them. Its generated Python nodes currently make their own decisions. Inspect CloverFlex/tools-dev/{build,common,axis,ramp,finish,bank,barriers,lights,tunnels,trench,heavy,groups,upgrade}.py. Make generator changes in source and regenerate the HDA. Retain existing input UUIDs, links, curve edits and overrides. Update hard-coded input counts and any install assumptions.

Reproduce the placement issue in a test copy. The instance moved from Y14 to Y39 while Fallback_Surface_Y stayed at local 42. For a test surface of world Y56 the correct local values are 42 and 17 respectively. With thresholds 17 and 25, a road at local 0 should now use cut-and-cover and an upper deck at local 10 should have only 7 blocks of cover. Confirm actual terrain coordinates and height conventions. Keep engine defaults distinct from HDA defaults.

## 2. Establish one shared route model

Use stable asset-local route IDs for each axis, carriageway, collector, loop and ramp. Represent distance along a route in blocks, with stable anchors at junctions and editable curve control points. Store paint as sparse intervals or sampled curves relative to anchors. Remap surviving intervals on XZ edits, lane widening, merge relocation and curve reversal. Translation, rotation and mirroring must keep paint attached. Flag ambiguous topology edits and allow reassignment. Never silently transfer paint to another carriageway.

Expose typed channels to HDAs through the graph and sandboxed Python evaluator. Each channel declares ID, name, units, type, range, default, blend rules and applicable routes. Support scalar weights, numeric targets, masks and exclusive enums. Provide a small example HDA using a non-road property to prove reuse. Do not hard-code CloverFlex names in the brush engine.

Resolve each station once. All geometry, lighting, material groups, support placement, DIG/CLEAR regions, preview and export must consume the same evaluated profile. Avoid separate decisions per voxel. Preserve the original footprint and road alignment while changing modes. In particular inspect the whole-asset full flag and collector expansion in tunnels.py so a single painted portal cannot move unrelated roads.

## 3. Paint UX

Add a Route Paint tool for selected assemblies, with a discoverable button in Properties. Show route and direction, selected channel, target value, radius in blocks, strength, falloff, and overlay legend. Display the hovered distance, world and local deck heights, terrain source, cover, automatic choice, override, resolved result and any blocking reason. Add a longitudinal profile view sharing the same selection and brush.

Provide paint, erase-to-auto, smooth numeric values, sample, fill between two clicks, lock, hide, isolate, invert mask and clear selected channel. Offer exact start/end and numeric input. One stroke is one undo operation. Escape cancels. Avoid shortcut conflicts. Allow targeting one direction, both directions, a ramp, a collector, or an explicit route set. Lock the target during a stroke. At stacked crossings use 3D depth picking and a route cycle control. Allow hidden underground routes to be selected through a cutaway or profile view. Painting one deck must never bleed onto another.

Use continuous falloff for height, depth and other numeric channels. For structures, paint a categorical target with confidence. Resolve a single mode per station deterministically. Default to a hard brush for structure. Show a preview of the snapped interval before committing. Handle short runs, transition lengths and incompatible requests with visible diagnostics. No random block mixing or flickering boundaries. Erasing reveals underlying automatic decisions and previous layers. Document precedence and retain legacy segment overrides as an editable baseline.

## 4. Construction modes and transitions

Provide Auto, At Grade, Embankment (Dam), Bridge, Open Cutting, Retained Trench, Cut-and-Cover, and Deep Tunnel. Use existing LOW_TUNNEL for cut-and-cover if compatible. Distinguish a sloped open cutting from a narrow open trench with retaining walls. Migrate legacy TRENCH behavior without changing old scenes unexpectedly.

Use measured solid ground for cover and lakebed, water surface for freeboard, and a separate world-space fallback datum for unloaded terrain. Show unknown/stale samples. Invalidate affected terrain and previews on instance movement or terrain edits. Never interpret unloaded terrain as zero. Preserve legacy local fallback settings until explicitly migrated. Expose a picker for world surface height and a recapture action. Avoid sampling the generated preview as natural terrain.

Preserve CloverFlex Tunnel_Depth and Deep_Tunnel_Depth. Show exact inclusive boundaries and validate threshold ordering. Permit a bridge over land, a dam across water, or a retained trench in place of a slope. Where a requested mode would expose a roof, bury traffic, create unsupported spans or break clearance, identify the affected interval and suggested remedy. Keep the last valid preview and prevent invalid realization.

Build portals, wing walls and abutments only at real mode boundaries. Allow a continuous covered junction where routes meet. Keep bores separate by direction and separate through traffic from exits until their actual split or merge. Preserve smooth-stone shoulders, stone-brick stair gutters, standing road torches, and the approved stepped deep arch. Fit excavation to the actual shell, including partial-block seams. Preserve rock between stacked bores. No trench alongside a buried dam, overlapping excavation and retained material, or pillars inside embankments.

## 5. Vertical design and lake crossings

Add a central Elevation panel with an overall datum and independent controls for both motorways. Include absolute world Y and local offsets, crossing height, approach heights, hold-elevation length per end, descent amount per end, maximum grade, grade transition length and minimum crossing clearance. Show the resulting grade and clearance. Give an upper road at +10 examples ending at +10, +6 and 0. Let the road follow a hillside using asymmetric end elevations or a painted profile. Keep the unedited legacy profile selectable.

Separate the horizontal path from its vertical profile. Support draggable elevation keys, locked heights and slopes, and paintable grade offsets. Solve ramps from the actual parent deck heights and slopes at movable junctions. Recompute both connected approaches when a junction moves. Quantize after solving, respecting Minecraft full/half block rules. Apply to pavement, markings, gutters, lighting, bores, supports and excavation together. Diagnose insufficient ramp length instead of making a sudden step.

For embankments expose base mode (solid terrain/lakebed, fixed world Y, relative depth), extra downward extension, embed depth, maximum depth, toe width and side slope. Allow local painting. Extend each side down to solid ground with the existing 1:1 default, hollow shell and stone-brick backing. Preserve the deck elevation when adjusting the base. Provide sealed underwater ends and an explicit water-handling preview. If bed data is missing or a depth limit is reached, mark unresolved spans and offer a bridge or explicit base. Do not silently fill lakes, leave floating toes, or build solid volumes. Bridge mode must replace the dam locally, using aligned H supports, sensible abutments and supports reaching the bed. Never obstruct another route.

## 6. Performance, validation and delivery

Update the brush overlay immediately. Re-evaluate only dirty station intervals with overlap for transitions and dependent junctions. Coalesce drag updates, cancel outdated jobs, and discard stale results. Use a lightweight preview while dragging and an exact rebuild on release. Include paint revisions, terrain and transforms in cache keys. Compare incremental output against a clean rebuild. Report hardware, warm/cold timing, p50/p95 preview latency, peak memory, regenerated chunks, block counts and excavation volume. Do not claim unmeasured speedups.

Implement and test in milestones. First demonstrate a painted bridge replacing part of a dam on one route, undo/redo and persistence. Then add vertical profiles, lakebed extension, the remaining modes, transitions and optimized preview. Complete all milestones.

Run repository tests and extend the CloverFlex regression tools. Include the following acceptance cases.

1. Old unpainted scenes load unchanged. Save, reopen, duplicate, move, rotate, mirror and edit a painted route. Verify deterministic results and instance isolation.
2. Paint the upper crossing only. Verify unchanged lower geometry outside dependency boundaries. Move a merge and a loop. Confirm no unconnected ramps, paint drift or lane loss.
3. Exercise depths 16, 17, 24 and 25 with the CloverFlex defaults. Move the asset vertically with and without loaded terrain. Check mixed open, shallow and deep sections and portals.
4. Paint bridge, dam and bridge across a sloping lakebed. Check support contact, toe continuity, shell material cost, water handling and clearance.
5. Test upper-road descent of zero, partial descent, full descent and an asymmetric hillside. Test an impossible grade and verify actionable feedback and safe recovery.
6. Recheck all stair states against Minecraft's own neighbor logic, all divider-end stair runs, isolated pillars, half-block lining gaps, torch support, dark pavement and Heavymatic overlap. Adapt existing CheckJoins.java, noses.py, seams.py, bore_light.py and related fixtures to multiple profiles. Keep a baseline test for the approved tunnel.
7. Test in an isolated Minecraft scene copy. Capture before/after views of the brush, profile, stacked crossing, tunnel transitions, lake crossing and hillside. Do not change the original world or publish externally. Report any live tests you could not run.

Deliver the implementation, generated assets, tests, benchmark results, annotated screenshots, a short user guide, and migration and rollback instructions. List any remaining limitations clearly.
