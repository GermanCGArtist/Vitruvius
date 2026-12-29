package dev.vitruvius.editor;

import dev.vitruvius.Compat;
import dev.vitruvius.editor.core.AssemblyBounds;
import dev.vitruvius.editor.core.AssemblyNode;
import dev.vitruvius.editor.core.BakeParts;
import dev.vitruvius.editor.core.FolderNode;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.ObjectNode;
import dev.vitruvius.editor.core.ProjectNode;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.io.ProjectLayout;
import dev.vitruvius.editor.io.ZipExport;
import dev.vitruvius.editor.mc.Bake;
import dev.vitruvius.editor.mc.LinkPaths;
import dev.vitruvius.editor.ui.ToastQueue;
import dev.vitruvius.scene.BuildFiles;
import dev.vitruvius.scene.ExportScene;
import dev.vitruvius.schematic.SchematicIo;
import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The exports of the editor (DESIGN: Export menus). Everything is written to {@code schematics/exports/} under a name
 * that is not taken yet, and a toast says where. Planning reads the model on the render thread; the file work runs
 * sequentially through a daemon export queue so big bakes or zips do not stall the game or compete for memory, and
 * its toast is posted back to the client thread.
 */
public final class EditorExports {
    /** Cap clipboard copies safely below LWJGL's 64 KB MemoryStack used by SDL_SetClipboardText (UTF-8 can be up to 4 bytes/char). */
    private static final int MAX_CLIPBOARD_CHARS = 32_000;
    private static final int BUILD_JOB_PART_SIZE = 50;
    private static final ExecutorService EXPORT_QUEUE = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "vitruvius-export");
        t.setDaemon(true);
        return t;
    });
    private static final AtomicInteger QUEUED = new AtomicInteger();

    private final EditorSession s;

    EditorExports(EditorSession s) {
        this.s = s;
    }

    public Path dir() {
        return s.schematicsDir().resolve(ZipExport.EXPORTS_DIR);
    }

    private String shown(Path file) {
        try {
            return s.schematicsDir().relativize(file.toAbsolutePath().normalize()).toString().replace('\\', '/');
        } catch (IllegalArgumentException e) {
            return file.toString();
        }
    }

    // ------------------------------------------------------------------------------------------ zips

    /** The linked file of an assembly (seen from {@code base}; null for one in the model) for the planner. */
    private ZipExport.LinkedFile linkedFile(AssemblyNode a, Path base) {
        AssemblyBounds.Linked l = s.linkedParts(a, base);
        Path target = s.linkTarget(a, base);
        if (l == null || target == null) return null;
        String name = target.getFileName().toString();
        if (ProjectLayout.isProjectFileName(name) && target.getParent() != null) name = target.getParent().getFileName().toString();
        else if (name.toLowerCase().endsWith(ProjectLayout.ASSEMBLY_EXT)) name = name.substring(0, name.length() - ProjectLayout.ASSEMBLY_EXT.length());
        return new ZipExport.LinkedFile(LinkPaths.identity(target), name, l.parts(), l.base());
    }

    private ZipExport.Resolver resolver() {
        return new ZipExport.Resolver() {
            @Override
            public Path file(ObjectNode o, Path base) {
                return s.fileOf(o, base);
            }

            @Override
            public ZipExport.LinkedFile link(AssemblyNode a, Path base) {
                return linkedFile(a, base);
            }
        };
    }

    /** Assembly (.zip): the {@code .lasm} of its parts plus every file they use, nested {@code .lasm} files included. */
    public void exportAssembly(AssemblyNode a) {
        String blocked = s.linkExportBlockReason(a);
        if (blocked != null) {
            s.toast(ToastQueue.Level.ERROR, "Cannot export \"" + a.name() + "\": " + blocked);
            return;
        }
        List<Node> parts;
        Path base = null;
        if (a.isLinked()) {
            AssemblyBounds.Linked l = s.linkedParts(a, null);
            if (l == null) {
                s.toast(ToastQueue.Level.WARN, "The linked file of \"" + a.name() + "\" cannot be read");
                return;
            }
            parts = l.parts();
            base = l.base();
        } else {
            parts = new ArrayList<>(a.children());
        }
        zip(a.name(), ZipExport.planNodes(a.name(), parts, base, resolver()));
    }

    /** Folder (.zip): a {@code .lasm} of what the folder holds plus its files. */
    public void exportFolder(FolderNode f) {
        zip(f.name(), ZipExport.planNodes(f.name(), new ArrayList<>(f.children()), null, resolver()));
    }

    /** Selection (.zip): a {@code .lasm} of the selected nodes plus their files. */
    public void exportSelection(List<Node> nodes) {
        List<Node> top = topMost(nodes);
        for (Node n : top) {
            String blocked = firstExportBlock(n);
            if (blocked != null) {
                s.toast(ToastQueue.Level.ERROR, "Cannot export selection: " + blocked);
                return;
            }
        }
        if (top.isEmpty()) {
            s.toast(ToastQueue.Level.INFO, "Nothing selected to export");
            return;
        }
        zip(top.size() == 1 ? top.get(0).name() : "Selection", ZipExport.planNodes("Selection", top, null, resolver()));
    }

    /** Project (.zip): the project folder without {@code .cache} and {@code .trash}. Saves the project first. */
    public void exportProject(ProjectNode p) {
        s.projects().save(p.id());
        try {
            zip(p.name(), ZipExport.planProject(s.projectDir(p)));
        } catch (IOException e) {
            s.toast(ToastQueue.Level.ERROR, "Cannot read the project folder: " + e.getMessage());
        }
    }

    private void zip(String name, ZipExport.Plan plan) {
        Path out = dir().resolve(ZipExport.uniqueName(dir(), name, ".zip"));
        List<String> warnings = plan.warnings();
        async("zip " + name, () -> {
            ZipExport.write(plan, out);
            return "Exported to " + shown(out) + (warnings.isEmpty() ? "" : " (" + warnings.size() + " warning" + (warnings.size() == 1 ? "" : "s") + ": " + warnings.get(0) + ")");
        }, warnings.isEmpty() ? ToastQueue.Level.INFO : ToastQueue.Level.WARN);
    }

    // ------------------------------------------------------------------------------------------ litematic

    /**
     * Export as .litematic for one object: its file, copied; an object that loses blocks to Booleans or to objects in
     * front is written without them, as the world shows it.
     */
    public void exportLitematic(ObjectNode o) {
        Path src = s.fileOf(o);
        if (src == null || !Files.isRegularFile(src)) {
            s.toast(ToastQueue.Level.WARN, "The file of \"" + o.name() + "\" is missing");
            return;
        }
        String base = o.name();
        String file = src.getFileName().toString();
        if (!base.isBlank() && !file.toLowerCase().startsWith(base.toLowerCase())) file = base + ProjectLayout.SCHEMATIC_EXT;
        Path out = dir().resolve(ZipExport.uniqueName(dir(), stripExt(file), ProjectLayout.SCHEMATIC_EXT));
        BakeParts.Part part = new BakeParts.Part(o, "", null, s.scene().worldTransform(o), null);
        ExportScene.Cut cut = s.exportScene(List.of(part)).cutOf(part);
        async("litematic " + o.name(), () -> {
            long removed = ExportScene.writeCut(src, part.world(), cut.open(), out);
            if (removed > 0) return "Exported to " + shown(out) + " (without " + removed + " blocks lost to Booleans or objects in front)";
            if (BuildFiles.isLitematic(src)) Files.copy(src, out);
            else SchematicIo.writeLitematic(SchematicIo.read(src), out);   // .schem and .nbt sources
            return "Exported to " + shown(out);
        }, ToastQueue.Level.INFO);
    }

    /** Bake to one .litematic: every placed copy of the nodes (array copies, linked parts) merged, one sub-region per part. */
    public void bake(List<Node> nodes, String name) {
        List<Node> top = topMost(nodes);
        for (Node n : top) {
            String blocked = firstExportBlock(n);
            if (blocked != null) {
                s.toast(ToastQueue.Level.ERROR, "Cannot bake: " + blocked);
                return;
            }
        }
        AssemblyBounds.Env env = s.boundsEnv();
        List<BakeParts.Part> parts = new ArrayList<>();
        for (Node n : top) {
            Transform parent = n.parent() == null ? Transform.IDENTITY : s.scene().worldTransform(n.parent());
            parts.addAll(BakeParts.collect(List.of(n), parent, null, env));
        }
        bakeParts(parts,name);
    }

    public void bakeParts(List<BakeParts.Part> parts,String name){
        parts.removeIf(p -> p.object().wire());
        if (parts.isEmpty()) {
            s.toast(ToastQueue.Level.INFO, "Nothing to bake");
            return;
        }
        ExportScene placed = s.exportScene(parts);
        java.util.Map<BakeParts.Part, ExportScene.Cut> cuts = new java.util.IdentityHashMap<>();
        for (BakeParts.Part p : parts) cuts.put(p, placed.cutOf(p));
        String file = ZipExport.uniqueName(dir(), name == null || name.isBlank() ? "Bake" : name, ProjectLayout.SCHEMATIC_EXT);
        String stem = stripExt(file);
        Path out = dir();
        async("bake " + stem, () -> {
            Files.createDirectories(out);
            Bake.Result r = Bake.bake(parts, p -> s.fileOf(p.object(), p.base()), p -> cuts.get(p).open(), out, stem, Compat.playerName());
            if (!r.ok()) throw new IOException(r.error());
            return "Baked " + r.regions() + " sub-regions, " + r.blocks() + " blocks to " + shown(r.file())
                    + (r.cut() > 0 ? " (without " + r.cut() + " blocks lost to Booleans or objects in front)" : "")
                    + (r.skippedParts() > 0 ? " (" + r.skippedParts() + " parts skipped: file missing)" : "");
        }, ToastQueue.Level.INFO);
    }

    /** Bake a whole project. */
    public void bakeProject(ProjectNode p) {
        bake(new ArrayList<>(p.children()), p.name());
    }

    // ------------------------------------------------------------------------------------------ helpers

    private static String stripExt(String f) {
        int i = f.lastIndexOf('.');
        return i > 0 ? f.substring(0, i) : f;
    }

    private String firstExportBlock(Node root) {
        for (Node n : root.subtree()) {
            if (n instanceof AssemblyNode a && a.isLinked()) {
                String why = s.linkExportBlockReason(a);
                if (why != null) return a.name() + ": " + why;
            }
        }
        return null;
    }

    private static List<Node> topMost(List<Node> nodes) {
        List<Node> out = new ArrayList<>();
        for (Node n : nodes) {
            boolean covered = false;
            for (Node x = n.parent(); x != null; x = x.parent()) if (nodes.contains(x)) covered = true;
            if (!covered && (n instanceof ObjectNode || n instanceof AssemblyNode || n instanceof FolderNode)) out.add(n);
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------ Manhattan

    /**
     * Build job for Manhattan / LLM: the Litematica placements of the selection (every array copy and every copy made
     * by an arrayed or linked assembly) as a text an LLM can turn into a Manhattan build script. Copied to the
     * clipboard and saved to {@code exports/<label>.manhattan.txt}. Placements are read now; the blocks are counted on
     * the worker.
     */
    public void buildJob(List<Node> nodes, String label) {
        var core = dev.vitruvius.editor.mc.Reconciler.core();
        if (core == null || nodes.isEmpty()) {
            s.toast(ToastQueue.Level.INFO, "Nothing selected to export");
            return;
        }
        java.util.Set<java.util.UUID> roots = new java.util.HashSet<>();
        for (Node n : nodes) roots.add(n.id());
        var port = dev.vitruvius.editor.mc.VitruviusPlacementPort.shared();
        var live = dev.vitruvius.scene.LiveScene.shared();
        record Pending(dev.vitruvius.editor.mc.PlacementState st, String object, String cell, String project,
                       dev.vitruvius.editor.core.Box world, dev.vitruvius.schematic.Schematic loaded,
                       dev.vitruvius.scene.LivePlacement cut) {}
        var allPlaced = live.placements();
        List<Pending> todo = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        int notPlaced = 0;
        for (var r : core.cellRefs()) {
            boolean inScene = s.scene().byId(r.object().id()) == r.object();
            if (!under(inScene ? r.object() : r.owner(), roots)) continue;
            String id = r.placementId();
            var st = id == null ? null : port.read(id);
            var lp = id == null ? null : live.placement(id);
            if (st == null || (st.file() == null && lp == null)) {
                notPlaced++;
                continue;
            }
            if (!seen.add(id)) continue;
            dev.vitruvius.schematic.Schematic sch = lp != null ? lp.schematic() : null;
            dev.vitruvius.editor.core.Vec3i size = sch != null
                    ? new dev.vitruvius.editor.core.Vec3i(sch.sizeX(), sch.sizeY(), sch.sizeZ())
                    : dev.vitruvius.editor.mc.SchematicInfo.shared().size(st.file());
            if (size == null) size = new dev.vitruvius.editor.core.Vec3i(1, 1, 1);
            todo.add(new Pending(st, r.object().name(), r.cell(), r.project() == null ? null : r.project().name(),
                    dev.vitruvius.editor.core.Box.ofSize(size).transformed(r.world()),
                    st.enabled() ? sch : null,
                    lp != null && lp.isActive() && BuildFiles.mayDiffer(lp, allPlaced) ? lp : null));
        }
        if (todo.isEmpty()) {
            s.toast(ToastQueue.Level.INFO, notPlaced > 0 ? "The schematics are not placed in LiveScene yet (wrong world or dimension?)"
                    : "No schematics in the selection");
            return;
        }
        String baseName = safe(label);
        Path outDir = dir();
        int skipped = notPlaced;
        async("build job " + label, () -> {
            java.util.Map<Path, java.util.Optional<java.util.Map<String, Long>>> counts = new java.util.HashMap<>();
            java.util.function.Function<Pending, dev.vitruvius.editor.io.BuildJobText.Entry> toEntry = p -> {
                java.util.Map<String, Long> blocks;
                if (!p.st().enabled()) {
                    blocks = java.util.Map.of();
                } else if (p.cut() != null) {   // Booleans or overlaps: count what schem_build will build
                    blocks = BuildFiles.shownBlocks(live, p.cut());
                } else if (p.st().file() != null) {
                    blocks = counts.computeIfAbsent(p.st().file(), f -> {
                        var sc = p.loaded() != null ? p.loaded() : dev.vitruvius.schematic.SchematicCache.shared().getOrNull(f);
                        return java.util.Optional.ofNullable(sc == null ? null : countBlocks(sc));
                    }).orElse(null);
                } else {
                    blocks = p.loaded() == null ? null : countBlocks(p.loaded());
                }
                String fileLabel = p.st().file() != null ? shown(p.st().file()) : "(in-memory HDA)";
                return new dev.vitruvius.editor.io.BuildJobText.Entry(p.st().name(), p.object(), p.cell(), p.project(),
                        fileLabel, mcRotName(p.st().rot()), mcMirrorName(p.st().mirror()), p.st().enabled(), p.world(), blocks);
            };
            Files.createDirectories(outDir);
            if (todo.size() <= BUILD_JOB_PART_SIZE) {
                List<dev.vitruvius.editor.io.BuildJobText.Entry> entries = new ArrayList<>(todo.size());
                for (Pending p : todo) entries.add(toEntry.apply(p));
                String text = dev.vitruvius.editor.io.BuildJobText.build(label, entries);
                boolean copied = text.length() <= MAX_CLIPBOARD_CHARS;
                if (copied) {
                    Minecraft.getInstance().execute(() -> {
                        try {
                            Minecraft.getInstance().keyboardHandler.setClipboard(text);
                        } catch (Throwable ignored) {
                            // SDL_SetClipboardText uses LWJGL's 64 KB MemoryStack; never crash the game on clipboard failure
                        }
                    });
                }
                Path file = outDir.resolve(baseName + ".manhattan.txt");
                String where;
                try {
                    Files.writeString(file, text, java.nio.charset.StandardCharsets.UTF_8);
                    where = (copied ? ", saved to " : "Saved to ") + shown(file) + (copied ? "" : " (too large for clipboard)");
                } catch (IOException e) {
                    where = "; saving failed: " + e.getMessage();
                }
                return (copied ? "Copied the build job for Manhattan / LLM (" : "Build job for Manhattan / LLM (")
                        + entries.size() + " placements" + (skipped > 0 ? ", " + skipped + " not placed yet" : "") + ")" + where;
            }
            int totalParts = (todo.size() + BUILD_JOB_PART_SIZE - 1) / BUILD_JOB_PART_SIZE;
            int digits = Math.max(2, Integer.toString(totalParts).length());
            String fmt = "%s.part-%0" + digits + "d.manhattan.txt";
            for (int part = 0; part < totalParts; part++) {
                int from = part * BUILD_JOB_PART_SIZE;
                int to = Math.min(todo.size(), from + BUILD_JOB_PART_SIZE);
                List<dev.vitruvius.editor.io.BuildJobText.Entry> chunk = new ArrayList<>(to - from);
                for (int i = from; i < to; i++) chunk.add(toEntry.apply(todo.get(i)));
                String text = dev.vitruvius.editor.io.BuildJobText.build(label, chunk, part + 1, totalParts);
                Path partFile = outDir.resolve(String.format(java.util.Locale.ROOT, fmt, baseName, part + 1));
                Files.writeString(partFile, text, java.nio.charset.StandardCharsets.UTF_8);
            }
            return "Build job for Manhattan / LLM (" + todo.size() + " placements in " + totalParts + " parts"
                    + (skipped > 0 ? ", " + skipped + " not placed yet" : "") + ") saved to "
                    + shown(outDir) + "/" + baseName + ".part-*.manhattan.txt";
        }, ToastQueue.Level.INFO);
    }

    private boolean under(Node n, java.util.Set<java.util.UUID> roots) {
        for (; n != null; n = n.parent()) if (roots.contains(n.id())) return true;
        return false;
    }

    private static String safe(String name) {
        String t = name == null ? "" : name.strip().replaceAll("[^A-Za-z0-9._ -]", "_");
        return t.isBlank() ? "build-job" : t;
    }

    private void async(String label, Callable<String> job, ToastQueue.Level okLevel) {
        int pos = QUEUED.getAndIncrement();
        if (pos > 0) {
            s.toast(ToastQueue.Level.INFO, "Queued export: " + label + " (" + pos + " in queue)");
        }
        EXPORT_QUEUE.submit(() -> {
            String msg;
            ToastQueue.Level level = okLevel;
            try {
                msg = job.call();
            } catch (Exception | LinkageError e) {
                msg = "Export failed: " + e.getMessage();
                level = ToastQueue.Level.ERROR;
            } finally {
                QUEUED.decrementAndGet();
            }
            String text = msg;
            ToastQueue.Level lv = level;
            Minecraft.getInstance().execute(() -> s.toast(lv, text));
        });
    }

    private static java.util.Map<String, Long> countBlocks(dev.vitruvius.schematic.Schematic sc) {
        java.util.Map<String, Long> out = new java.util.LinkedHashMap<>();
        for (var reg : sc.regions().values()) {
            var g = reg.blocks();
            for (int y = 0; y < g.sizeY(); y++) {
                for (int z = 0; z < g.sizeZ(); z++) {
                    for (int x = 0; x < g.sizeX(); x++) {
                        String st = g.get(x, y, z);
                        if (dev.vitruvius.schematic.BlockPaletteGrid.isAir(st)) continue;
                        int br = st.indexOf('[');
                        String id = br >= 0 ? st.substring(0, br) : st;
                        out.merge(id, 1L, Long::sum);
                    }
                }
            }
        }
        return out;
    }

    private static String mcRotName(dev.vitruvius.editor.core.Rot r) {
        if (r == null) return "NONE";
        return switch (r) {
            case NONE -> "NONE";
            case CW_90 -> "CLOCKWISE_90";
            case CW_180 -> "CLOCKWISE_180";
            case CCW_90 -> "COUNTERCLOCKWISE_90";
        };
    }

    private static String mcMirrorName(dev.vitruvius.editor.core.Mirror m) {
        if (m == null) return "NONE";
        return switch (m) {
            case NONE -> "NONE";
            case LEFT_RIGHT -> "LEFT_RIGHT";
            case FRONT_BACK -> "FRONT_BACK";
        };
    }
}
