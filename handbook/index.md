# The builder’s handbook

<div class="plate">
<div><small>FIG. 01 &nbsp; / &nbsp; ARRAY STUDY</small><h2>Build a colonnade</h2>
<p>Start with one pillar. Repeat it along X, leaving two clear blocks between neighbours. How far does the last pillar move?</p>
<label for="copies">Pillars &nbsp; <output id="quantity">5</output></label>
<input id="copies" type="range" min="2" max="8" value="5">
<p id="measure" aria-live="polite">Last offset 12 blocks · Span 13 blocks</p>
</div>
<svg id="draft" viewBox="0 0 450 250" role="img" aria-label="Isometric study of one-block-wide pillars repeated along X"><defs><g id="column"><path fill="#eed6ad" d="M0 0l17 8v-97l-17-8Z"/><path fill="#ba774c" d="M17 8l17-8v-97l-17 8Z"/><path fill="#ffefce" d="M0-97l17-8 17 8-17 8Z"/><path fill="none" d="M0-24l17 8 17-8M0-48l17 8 17-8M0-72l17 8 17-8"/></g></defs>
<g id="row" stroke="#382c21" stroke-width="1.3"><use href="#column" x="85" y="115"/><use href="#column" x="136" y="139"/><use href="#column" x="187" y="163"/><use href="#column" x="238" y="187"/><use href="#column" x="289" y="211"/></g></svg>
</div>

**Try it in the Workbench.** Make a solid Box of size `(1,4,1)`. Connect it to [Array](nodes/array.md), set Step to `(3,0,0)` and wire the result to [Output](nodes/output.md). Five copies start at X offsets 0, 3, 6, 9 and 12. This drawing illustrates the spacing rule.

## Choose a project

- [Install and place your first schematic](start.md#place-your-first-schematic) — move a build and check your saved project.
- [Explore a terrain cutaway](field/heavymatica.md) — see what lies under a proposed dig.
- [Learn the Assembly Workbench](academy.md) — make a cube, inspect a shelf and expose a pillar’s controls.
- [Plan a build](field/planning.md) · [Organise a scene](field/editor.md) · [Share a project](field/collaboration.md)
- [Solve a Workbench problem](field/cookbook.md) — spacing, dimensions, symmetry and missing geometry.
- [Explore the example files](examples/README.md) — inspect the graph scripts before running them.

## Find a node by task
 
[Search the complete operation index](reference/operations.md) · [Keyboard controls](reference/controls.md) · [Troubleshooting](reference/troubleshooting.md)


[Make a shape](nodes/shape.md) · [Control a count](nodes/value.md) · [Repeat geometry](nodes/array.md) · [Combine layers](nodes/merge.md) · [Publish geometry](nodes/output.md)

Development preview · Minecraft 26.3 · Vitruvius 2.0.0-alpha.109. Illustrations are diagrams. In-game verification is pending.
