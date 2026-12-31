# Gemini task — faster Vitruvius HDA previews

Work in F:\workflow\Vitruvius. Implement and benchmark a faster interactive preview for procedural assemblies. Use highway/CloverFlex.vgs and the installed Muenchen Flex project as reproducible fixtures. Keep unrelated work intact. Use a disposable project copy for tests. Keep all measurements local.

## Establish a baseline

- Trace a parameter edit and a curve drag from Properties or Workbench through graph evaluation, Python nodes, SceneOutput.splitBlocks, file generation, mesh creation, upload and visible frame. Inspect GraphEvaluator, PythonNode, caches and cancellation. Determine whether switch evaluates unused branches.
- Measure cold open, warmed no-op, single edit and continuous drag separately. Report machine, JVM, heap, render settings, fixture revision, warmup and sample counts. Measure median and p95 input-to-visible latency, final convergence, render thread stalls, allocations, GC, queue depth, cache hits, regenerated nodes, disk writes, and chunk uploads. Distinguish CLI evaluation from in-game latency. Check the Vitruvius Performance Monitor. Preserve raw results.
- Reproduce 3/2 lanes with ten seeded curves, then 4/2, 4/4 and 2/2. Exercise northwest direct merge +11, split -10, loop split -8, merge +6, reset, undo and redo. Replay a deterministic 5-second curve drag at 20 edits/second and alternate two unrelated ramp edits. Compare Layout_Only and full detail. Include a small HDA and two instances sharing one source.

## Implement and self-test

Profile first. Prioritize coalescing stale edits, generation IDs to prevent late results, bounded immutable caches for unchanged upstream nodes, lazy switches, and reusing unchanged component meshes. Keep Minecraft GPU operations on the render thread. Include complete dependencies in cache keys, including curve points, transforms, parameters, seeds, source revisions, instance overrides and block states. Keep the last valid preview visible during evaluation. Offer lightweight geometry while dragging and automatically rebuild full detail on release. Never export or save draft geometry as final. Avoid special-casing CloverFlex in the engine.

Add deterministic automated regression tests and a repeatable benchmark command. Compare sorted final positions, exact states, component paths, bounds and validation diagnostics against uncached full evaluation. Include invalid curves, cancellation, project close during build, reload, visibility toggles and memory growth after 100 edits. Fail tests on blocking diagnostics even if the CLI returns success. Verify all 10 CloverFlex material leaves have disjoint, exhaustive membership.

Aim for p95 interactive feedback below 100 ms and at least 2x faster warm full rebuilds on the same machine. Report measured misses honestly. Run the tests and benchmark before and after. Verify in Minecraft if available. Return changed files, commands, results table, remaining bottlenecks and rollback steps. Do not publish, push, or replace the live mod without approval.
