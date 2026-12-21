# Vitruvius documentation masterplan

**Implementation owner: Sol · English only · Vitruvius 2.0 onward**

Build a GitHub-hosted handbook for Minecraft builders and technical players. Assume familiarity with Minecraft and teach procedural modelling from scratch. Give experienced designers direct routes to the reference. The Assembly Workbench gets the largest curriculum and example collection.

## Working agreement

1. Deliver the first milestone below and **stop for explicit owner approval**. Submit the preview, examples and evidence together. After approval, complete subsequent phases autonomously within this scope.
2. **Report every discovered product bug separately. Do not fix it**, including minor UI defects. Document reproducible behaviour and known limitations. For each defect record version, environment, minimal steps, expected and actual outcome, evidence and affected lessons. Link existing reports when available. If a defect prevents a lesson, mark it blocked and use a verified alternative. Correct documentation errors directly.
3. New work in the mod is limited to documentation capture, reference export, contextual help and example integration. Keep development tools out of production builds. Preserve existing gameplay, project formats and controls.
4. This is a specification. Proposed examples, shortcuts and integrations require verification before appearing as available features.

## Required delegation and continuity

Follow [AGENTS.md](AGENTS.md) and the [dispatch protocol](docs/agents/DISPATCH.md). Sol maintains the [queue](docs/agents/TASKS.md) and [resume note](docs/agents/HANDOFF.md). Use compact [task briefs](docs/agents/templates/BRIEF.md) with dependency fingerprints and resumable checkpoints. Keep internal coordination material out of public navigation and search. Demonstrate one worker restart during milestone 1 and verify that unchanged work survives while stale evidence is flagged. Include review effort and any available usage data in the owner review.

## Milestone 1 — reviewable end-to-end handbook

- [ ] Audit the target release and main separately. Record tag, commit, Minecraft, Java, Fabric, Liskov and renderer versions. Resolve the README versus editor guide conflict over Litematica by checking dependencies and running a clean installation. Check file locations, migration and save behaviour.
- [ ] Deliver a working GitHub Pages preview with the final navigation, search, responsive themes, version indicator and GitHub-readable Markdown.
- [ ] Publish illustrated installation, first schematic and Heavymatica excavation walkthroughs. Show the difference between previewing a cutaway and changing world blocks. Use a disposable world.
- [ ] Deliver three connected Workbench lessons covering a first shape, the built-in shelf and a configurable pillar. Include five complete reference pages for nodes used in those lessons. Choose actual registered names after inspection.
- [ ] Provide starting and solved files, verified downloads and one interactive parameter demonstration with a static equivalent. Show at least two parameter values and compare their output with the running mod.
- [ ] Run a repeatable capture scenario twice, demonstrate annotation regeneration, build the reference from actual metadata and run validation in GitHub Actions.
- [ ] Supply the owner with preview links, an example bundle, side-by-side captures, coverage report, test results and separate defect reports. Ask for review of visual identity, readability, lesson pacing, screenshots and interaction. **Do not expand the catalogue until approved.**

A milestone passes when a new player can install the recorded build, complete each lesson using only its linked prerequisites, reopen the saved results and match the expected screenshots. Record failures honestly. A successful site build alone cannot verify a Minecraft workflow.

## Repositories and publication

| Location | Responsibility |
|---|---|
| GermanCGArtist/Vitruvius | Markdown, site configuration, theme, generated reference, capture tooling, validation, help integration and maintenance instructions |
| GermanCGArtist/Vitruvius-Examples | Versioned assets, tutorial checkpoints, solutions, thumbnails, manifests, attribution and compatibility |

Use Material for MkDocs as the proposed starting point. Pin a working toolchain and document clean local build, preview, capture and verification commands. Preserve existing docs paths or supply redirects. Keep the README short with direct links to installation, the handbook, examples and troubleshooting. Use relative links and static images that work on GitHub without JavaScript.

Target [GitHub Pages](https://germancgartist.github.io/Vitruvius/). Build previews on pull requests. Deploy from trusted refs only. Keep the approved release site intact when a build fails. Test all paths beneath the project prefix.

- **Latest** follows the latest recommended published build, including alpha during the alpha period. Build from the corresponding source revision.
- **Development** follows main with a visible warning. Never silently substitute development instructions for a release.
- **Archive** preserves major versions going forward. Cover 1.x and standalone Heavymatica through migration guides. Show compatibility, last verified version and feature introduction or change badges where known.

## Reader routes and handbook contents

Open with a real build and five task links. Keep short tasks directly accessible without completing a course.

| Route | Chapters and outcomes |
|---|---|
| Start here | Requirements, installation, upgrades, migration, backups, first launch and first project |
| Build a schematic | Asset Browser, import, placement, camera, selection, gizmos, transforms, layers, holograms, verification, material planning, building tools and troubleshooting |
| Plan a megaproject | Scene tree, filters, visibility, locking, folders, saving, recovery, assemblies, linking, arrays, priority, Booleans, capture, export and server collaboration |
| Excavate an area | Heavymatica presets, dig, clear, flood, fill, protect, stairs, cutaways, outlines, hazards and exports |
| Design a structure | Shape generator, patterns, Workbench Academy, node encyclopedia and cookbook |
| Automate a workflow | Python, MCP, graph scripts, setup, permissions, limitations and reproducible examples |
| Look something up | Controls, configuration, file formats, API, compatibility, performance, troubleshooting, glossary and known issues |

Check every entry against the target build. Mark experimental capabilities explicitly. Distinguish client visuals, project edits and actions affecting a world. Explain recovery before destructive steps.

## Teaching and visual standards

Show the finished result first. Give prerequisites and starting state, then numbered actions with visible checkpoints. Explain why the result works, offer one experiment, diagnose common mistakes and finish with an independent challenge, solution and next lesson. Apply this progression across the editor, Heavymatica and Workbench. Keep **Essentials** visible, with **Understanding** and **Deep dive** available on demand.

Use graphite and warm off-white themes with restrained copper accents. Reserve blueprint grids and architectural drawings for chapter illustrations. Use readable type, shortcut badges, numbered figures, captions, alt text and keyboard-accessible controls. Test both themes, mobile layout, zoom and reduced motion. Provide a static fallback for every animation, comparison or interactive graph.

### Screenshot production

Use genuine in-game captures. Curate showcase compositions manually. Automate repeatable reference shots with a development-only scenario runner. Define fixture, seed, camera, time, weather, resolution, UI scale, language, renderer, window arrangement, selection and expected output. Wait for assets and geometry to finish loading. Fail visibly on missing fixtures. Keep clean originals separate from numbered overlays. Record scenario ID, build and capture settings alongside each image. Remove personal paths, chat and server details.

| Lesson | Required evidence |
|---|---|
| First schematic | Asset selected, placed hologram with gizmo, moved result and saved project reopened |
| Excavation | Same camera before and after cutaway, boundary controls and restored view |
| Shelf | Finished shelf, readable graph at each major step, selected parameters and changed output |
| Reference | Minimal graph, highlighted input and resulting geometry at two useful values where applicable |

Run graphics checks on a suitable Minecraft host. Separate them from headless site validation. If runtime access is missing, record pending verification and never substitute a mockup for runtime evidence.

## Workbench learning library

**Academy** teaches progressively. **Encyclopedia** explains individual nodes. **Cookbook** answers practical questions with reusable graph patterns. Cross-link all three by stable IDs. Search by intent, including “space blocks along a curve”, “vary a wall material” and “make height depend on width”.

Each registered node gets its own page. Generate identifiers, ports, types, defaults and supported bounds from code where available. Add human-written purpose, minimal graph, output, parameter experiments, common mistakes, performance notes, relevant mathematics, related nodes and downloadable files. Flag missing metadata for review. Use interactive previews where they faithfully represent the implementation.

### Proposed 26-project Workbench syllabus

| Stage | Projects and concepts |
|---|---|
| Beginner | Cube (connections), Bookshelf (composition), Pillar (parameters), Staircase (offsets), Garden Wall (repetition), Window (subtraction) |
| Intermediate | Roman Arch (curves), Modular Facade (reuse), Watchtower (stacking), Pitched Roof (relationships), Suspension Bridge (distribution), Weathered Wall (noise), Configurable Doorway (switches), Castle Battlements (alignment) |
| Advanced | Gothic Cathedral (nesting), Spiral Tower (trigonometry), Procedural Tree (randomness), Parametric Aqueduct (adaptive dimensions), Industrial Pipe Network (paths), Modular Storage Hall (dependencies), Terrain Generator (fields) |
| Expert | City Generator (scale), Redstone Laboratory (testing), Python Generator (scripts), AI-Assisted Builder (MCP), Procedural Megabase (capstone) |

Validate feasibility before production. Substitute an achievable project teaching the same concept if necessary. Track unsupported ideas separately. Include intermediate saves for complex lessons. Complement the course with the Cottage, Aqueduct, Roman Temple, Quarry, Industrial District and Megabase for everyday editor and terrain workflows.

## Shared examples and in-game help

Use one catalogue for the website and mod. Each entry carries a stable ID, title, difficulty, prerequisites, lesson ID, compatible versions, preview, licence, immutable download revision, checksum and checkpoint paths. Test opening and evaluating files in the declared version. Open copies in an isolated workspace. Preserve the user's open project and originals. Never auto-run downloaded scripts.

Generate concise offline help and website pages from the same records. Map UI elements to stable topic IDs. Check key conflicts before assigning a remappable contextual help shortcut. Add extended tooltips, inspector help, searchable offline nodes, settings and controls, version-aware handbook links, example loading and an optional offline handbook. Test with networking disabled and with unavailable example versions.

## Maintenance and release rules

Maintain a machine-readable inventory keyed by feature ID with source paths, page, examples, screenshots, target version, tested commit, evidence and review status. Generate a dashboard showing documented, illustrated, tested, verified and blocked counts separately. Flag related pages when source paths change. Require a documentation checklist for new features and record the process in repository instructions.

| Severity | Treatment |
|---|---|
| Critical | Block release for a broken handbook build, confirmed incorrect installation steps, broken essential references, invalid essential examples or absent guidance for a major new feature |
| Warning | Report potentially stale screenshots, changed controls, incomplete parameter coverage and affected lessons for review |
| Suggestion | Track additional examples, refinements and optional explanations |

Validate links, anchors, assets, metadata, generated output, example compatibility and essential tutorial results. Distinguish transient external failures from confirmed breakage. Use human review for claims automation cannot establish. Only critical documentation failures block a release.

## After owner approval

1. Expand core editor, building, migration and Heavymatica guides. Establish the full feature inventory and example catalogue.
2. Prioritise Workbench lessons and node coverage. Add cookbook search, interactive demonstrations and verified checkpoints in successive batches.
3. Complete in-game help, offline content, example browser, collaboration, automation and developer reference.
4. Rehearse release and archive deployment, test recovery from a failed publish and repeat the clean-install walkthrough. Deliver a coverage report, open defects, remaining limitations and maintenance instructions.

Completion requires evidence for each supported workflow, a page for every registered user-facing node, working example downloads, accessible static fallbacks and verified routing between the website and mod. Keep unresolved defects visible in the final handoff.
