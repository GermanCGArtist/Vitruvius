package dev.vitruvius.scene;

import dev.vitruvius.editor.core.AssemblyBounds;
import dev.vitruvius.editor.core.BakeParts;
import dev.vitruvius.editor.core.BooleanModifier;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.FrontOrder;
import dev.vitruvius.editor.core.HasFront;
import dev.vitruvius.editor.core.InstanceNode;
import dev.vitruvius.editor.core.Modifier;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.ObjectNode;
import dev.vitruvius.editor.core.ProjectNode;
import dev.vitruvius.editor.core.Scene;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.schematic.BlockPaletteGrid;
import dev.vitruvius.schematic.Schematic;
import dev.vitruvius.schematic.SchematicCache;
import dev.vitruvius.schematic.SchematicIo;
import dev.vitruvius.schematic.SchematicRegion;
import net.minecraft.nbt.CompoundTag;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;

/**
 * Which blocks a placed copy of an object loses to its Booleans and to objects in front, for exports and Apply. The
 * rules are those of {@link LiveScene}, but worked out from the model, so the result does not depend on what is loaded,
 * on local view or on the dimension the player is in.
 *
 * <p>{@link #around} and {@link #cutOf} read the model (client thread); {@link Cut#open} reads schematics (worker).
 */
public final class ExportScene {
    /** Whether the block of the copy at a world position is lost. Safe to ask from several threads. */
    @FunctionalInterface
    public interface Removal {
        Removal NONE = (x, y, z) -> false;

        boolean removes(int x, int y, int z);
    }

    /** The world and dimension a copy stands in. */
    private record Space(String world, String dim) {}

    private record Rule(BooleanModifier.Op op, UUID target) {}

    /** One placed copy. {@code nodes} are the object and everything above it: what a Boolean can name as its cutter. */
    private record Copy(Space space, Path file, Transform world, Box box, int front, UUID owner, boolean wire, boolean loose,
                        Set<UUID> nodes, List<Rule> rules) {}

    private final Scene scene;
    private final Space here;
    private final AssemblyBounds.Env env;
    private final BiFunction<ObjectNode, Path, Path> fileOf;
    private final List<Copy> copies = new ArrayList<>();

    private ExportScene(Scene scene, Space here, AssemblyBounds.Env env, BiFunction<ObjectNode, Path, Path> fileOf) {
        this.scene = scene;
        this.here = here;
        this.env = env;
        this.fileOf = fileOf;
    }

    /** Hard guard preventing interactive draft preview geometry from ever being exported or saved as final. */
    public static void requireNotDraft(LivePlacement placement) {
        if (placement != null && placement.isDraft()) {
            throw new IllegalStateException("Draft preview geometry cannot be exported or saved as final: " + placement.name());
        }
    }

    /**
     * Every visible copy in the worlds and dimensions these parts stand in.
     *
     * @param world  the world the player is in: where Loose objects stand
     * @param dim    the dimension the player is in
     * @param fileOf the file of an object relative to a base (null: the model's rule), or null
     */
    public static ExportScene around(Scene scene, List<BakeParts.Part> parts, String world, String dim, AssemblyBounds.Env env,
                                     BiFunction<ObjectNode, Path, Path> fileOf) {
        ExportScene out = new ExportScene(scene, new Space(world, dim), env, fileOf);
        Set<Space> spaces = new HashSet<>();
        for (BakeParts.Part p : parts) spaces.add(out.spaceOf(scene.projectOf(anchor(p))));
        for (ProjectNode p : scene.projects()) if (!p.hidden() && spaces.contains(out.spaceOf(p))) out.addAll(p);
        if (spaces.contains(out.here)) out.addAll(scene.loose());
        return out;
    }

    private void addAll(Node root) {
        for (BakeParts.Part p : BakeParts.collect(new ArrayList<>(root.children()), scene.worldTransform(root), null, env)) {
            Copy c = copyOf(p);
            if (c != null) copies.add(c);
        }
    }

    private Space spaceOf(ProjectNode p) {
        return p == null ? here : new Space(p.world(), p.dim());
    }

    /** The node of the scene a part belongs to: the object, or the link or instance that brings it. */
    private static Node anchor(BakeParts.Part p) {
        return p.holder() != null ? p.holder() : p.object();
    }

    private Copy copyOf(BakeParts.Part p) {
        ObjectNode o = p.object();
        Path file = fileOf.apply(o, p.base());
        Vec3i size = env.size(o, p.base());
        if (file == null || size == null || size.x() <= 0 || size.y() <= 0 || size.z() <= 0) return null;   // not placed either
        Node anchor = anchor(p);
        Node owner = anchor instanceof InstanceNode ? anchor : scene.ownerOf(anchor);
        ProjectNode project = scene.projectOf(anchor);
        Set<UUID> nodes = new HashSet<>();
        for (Node n = o; n != null; n = n.parent()) nodes.add(n.id());
        return new Copy(spaceOf(project), file, p.world(), Box.ofSize(size).transformed(p.world()),
                owner instanceof HasFront h ? h.front() : 0, owner.id(), o.wire(), project == null, nodes, rulesOf(o, -1));
    }

    private static List<Rule> rulesOf(ObjectNode o, int only) {
        List<Rule> out = new ArrayList<>();
        List<Modifier> mods = o.mods();
        for (int i = 0; i < mods.size(); i++) {
            if (only >= 0 && only != i) continue;
            if (mods.get(i) instanceof BooleanModifier b && b.enabled && b.targetId != null) out.add(new Rule(b.op, b.targetId));
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------ what a copy loses

    /** Everything this part loses. */
    public Cut cutOf(BakeParts.Part part) {
        return cutOf(part, -1);
    }

    /** What this part loses; with {@code onlyModifier >= 0} only to that Boolean of the object (for Apply). */
    public Cut cutOf(BakeParts.Part part, int onlyModifier) {
        Copy own = copyOf(part);
        for (Node n = anchor(part); n != null; n = n.parent()) if (n.hidden()) return new Cut(List.of(), List.of());
        if (own == null || own.wire()) return new Cut(List.of(), List.of());
        List<Winner> winners = new ArrayList<>();
        if (onlyModifier < 0) {
            for (Copy c : copies) {
                if (c.wire() || c.owner().equals(own.owner()) || !c.space().equals(own.space())) continue;
                if (FrontOrder.compare(c.front(), c.owner(), own.front(), own.owner()) >= 0) continue;
                // old Loose placements nobody numbered never trim and are never trimmed by an unnumbered object
                if (c.front() <= 0 && (c.loose() || own.loose())) continue;
                if (c.box().intersect(own.box()).isEmpty()) continue;
                winners.add(new Winner(c, cutters(c, c.rules(), own.box())));
            }
        }
        return new Cut(winners, cutters(own, rulesOf(part.object(), onlyModifier), own.box()));
    }

    private record Winner(Copy copy, List<Cutter> cutters) {}

    private record Cutter(BooleanModifier.Op op, List<Copy> copies) {}

    /** The Booleans of a copy with the copies of their targets near {@code within}. A target that is not there is ignored. */
    private List<Cutter> cutters(Copy of, List<Rule> rules, Box within) {
        List<Cutter> out = new ArrayList<>();
        for (Rule r : rules) {
            if (of.nodes().contains(r.target())) continue;
            boolean any = false;
            List<Copy> near = new ArrayList<>();
            for (Copy c : copies) {
                if (!c.nodes().contains(r.target()) || !c.space().equals(of.space())) continue;
                any = true;
                if (c.box().intersect(within).isPresent()) near.add(c);
            }
            if (any) out.add(new Cutter(r.op(), near));
        }
        return out;
    }

    /** What one copy loses, before any schematic was read. */
    public static final class Cut {
        private final List<Winner> winners;
        private final List<Cutter> cutters;

        private Cut(List<Winner> winners, List<Cutter> cutters) {
            this.winners = winners;
            this.cutters = cutters;
        }

        /** Reads the schematics of the cutters and of the objects in front. */
        public Removal open() throws IOException {
            if (winners.isEmpty() && cutters.isEmpty()) return Removal.NONE;
            Map<Copy, LivePlacement> loaded = new HashMap<>();
            Removal own = open(cutters, loaded);
            List<LivePlacement> front = new ArrayList<>();
            List<Removal> frontCut = new ArrayList<>();
            for (Winner w : winners) {
                front.add(load(w.copy(), loaded));
                frontCut.add(open(w.cutters(), loaded));
            }
            return (x, y, z) -> {
                if (own.removes(x, y, z)) return true;
                for (int i = 0; i < front.size(); i++) {
                    if (front.get(i).solidAt(x, y, z) && !frontCut.get(i).removes(x, y, z)) return true;
                }
                return false;
            };
        }

        private static Removal open(List<Cutter> cutters, Map<Copy, LivePlacement> loaded) throws IOException {
            if (cutters.isEmpty()) return Removal.NONE;
            List<BooleanModifier.Op> ops = new ArrayList<>();
            List<List<LivePlacement>> targets = new ArrayList<>();
            for (Cutter c : cutters) {
                List<LivePlacement> ps = new ArrayList<>();
                for (Copy copy : c.copies()) ps.add(load(copy, loaded));
                ops.add(c.op());
                targets.add(ps);
            }
            return (x, y, z) -> {
                for (int i = 0; i < ops.size(); i++) {
                    boolean hit = false;
                    for (LivePlacement p : targets.get(i)) {
                        if (p.solidAt(x, y, z)) {
                            hit = true;
                            break;
                        }
                    }
                    if (hit == (ops.get(i) == BooleanModifier.Op.DIFFERENCE)) return true;
                }
                return false;
            };
        }

        private static LivePlacement load(Copy c, Map<Copy, LivePlacement> loaded) throws IOException {
            LivePlacement p = loaded.get(c);
            if (p == null) {
                Schematic s;
                try {
                    s = SchematicCache.shared().get(c.file());
                } catch (IOException e) {
                    throw new IOException("cannot read " + c.file().getFileName() + ", which cuts this object", e);
                }
                p = new LivePlacement("export", null, c.file(), s, c.world(), true, true, 0, null, List.of(), Set.of());
                loaded.put(c, p);
            }
            return p;
        }
    }

    // ------------------------------------------------------------------------------------------ writing

    /**
     * Writes {@code source}, placed at {@code world}, without the removed blocks and their block entities. Regions,
     * sizes and positions stay as they are. Writes nothing when nothing is removed.
     *
     * @return the number of removed blocks
     */
    public static long writeCut(Path source, Transform world, Removal removal, Path target) throws IOException {
        Files.createDirectories(target.toAbsolutePath().getParent());
        if (removal == Removal.NONE) return 0;
        Schematic s = SchematicCache.shared().get(source);
        long removed = 0;
        Map<String, SchematicRegion> regions = new LinkedHashMap<>();
        for (SchematicRegion r : s.regions().values()) {
            BlockPaletteGrid from = r.blocks();
            BlockPaletteGrid.Builder to = BlockPaletteGrid.builder(from.sizeX(), from.sizeY(), from.sizeZ());
            for (int y = 0; y < from.sizeY(); y++) {
                for (int z = 0; z < from.sizeZ(); z++) {
                    for (int x = 0; x < from.sizeX(); x++) {
                        String state = from.get(x, y, z);
                        if (BlockPaletteGrid.isAir(state)) continue;
                        if (lost(r, world, removal, x, y, z)) removed++;
                        else to.set(x, y, z, state);
                    }
                }
            }
            List<CompoundTag> tiles = new ArrayList<>();
            for (CompoundTag t : r.blockEntities()) {
                if (!lost(r, world, removal, t.getIntOr("x", 0), t.getIntOr("y", 0), t.getIntOr("z", 0))) tiles.add(t);
            }
            regions.put(r.name(), new SchematicRegion(r.name(), r.posX(), r.posY(), r.posZ(), to.build(), tiles, r.entities()));
        }
        if (removed == 0) return 0;
        Schematic cut = new Schematic(s.name(), s.author(), s.description(), s.timeCreated(), System.currentTimeMillis(),
                s.sizeX(), s.sizeY(), s.sizeZ(), regions, s.originX(), s.originY(), s.originZ());
        Path part = target.resolveSibling(target.getFileName() + ".part");
        try {
            SchematicIo.writeLitematic(cut, part);
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(part);
        }
        return removed;
    }

    private static boolean lost(SchematicRegion r, Transform world, Removal removal, int x, int y, int z) {
        Vec3i w = world.apply(new Vec3i(r.posX() + x, r.posY() + y, r.posZ() + z));
        return removal.removes(w.x(), w.y(), w.z());
    }
}
