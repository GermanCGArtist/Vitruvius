package dev.vitruvius.editor.mc;

import dev.vitruvius.Compat;
import dev.vitruvius.editor.core.BooleanModifier;
import dev.vitruvius.editor.core.HasFront;
import dev.vitruvius.editor.core.Modifier;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.ObjectNode;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.io.Migration1x;
import dev.vitruvius.scene.LivePlacement;
import dev.vitruvius.scene.LiveScene;
import dev.vitruvius.schematic.SchematicCache;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Runs the reconciler every client tick (EDITOR-2.0 section 4) and owns the editor's session: the
 * {@link ProjectManager}, the {@link ReconcileCore} and the world-join sequence.
 *
 * <p>On a join it waits {@link #JOIN_GRACE} ticks (Litematica loads the placements of the world about then), then
 * enters the world: migrates the 1.x configs the first time, opens the projects this world had open, and schedules a
 * chunk rebuild of everything it manages a little later (copies of one schematic sometimes come up with chunks
 * missing, as the 1.x arrays found). After that every tick runs one pass. A failure anywhere is logged once and
 * switches the editor off until the next join, so the 1.x behaviour is never in the way.
 *
 * <p>The static queries at the bottom are for the placement list: which placements the model owns.
 */
public final class Reconciler {
    private Reconciler() {}

    /** Ticks after a join before the placements are looked at. */
    static final int JOIN_GRACE = 40;

    private static ProjectManager pm;
    private static ReconcileCore core;
    private static Object lastLevel;
    /** The world left last (its placements are still remembered by the port). */
    private static String leftWorld;
    private static int tick;
    private static int sinceJoin;
    private static boolean ready;
    private static boolean failed;

    private static Map<String, Map<String, String>> lastRuntime = Map.of();
    private static int runtimeDirtyAt = -1;

    private static Path runtimeFile(String world) {
        return RuntimeStore.file(dev.vitruvius.VitruviusPaths.configDir(), world);
    }

    /** Writes the runtime placements when they changed: at most every 5 s, or at once with {@code force}. */
    private static void saveRuntime(boolean force) {
        String w = pm.world();
        if (core == null || w == null) return;
        Map<String, Map<String, String>> now = core.runtimeIds();
        if (now.equals(lastRuntime)) {
            runtimeDirtyAt = -1;
            return;
        }
        if (runtimeDirtyAt < 0) runtimeDirtyAt = tick;
        if (!force && tick - runtimeDirtyAt < 100) return;
        RuntimeStore.write(runtimeFile(w), now);
        lastRuntime = now;
        runtimeDirtyAt = -1;
    }
    private static String reportedFailure;

    private static volatile Map<String, ObjectNode> baseOwners = Map.of();
    private static volatile Map<String, String> copyParents = Map.of();
    private static int lastNodeCount = -1;
    private static int lastRulesSyncTick = -100;

    private static void init() {
        if (pm != null) return;
        pm = new ProjectManager(new ProjectManager.Env() {
            @Override
            public Path configDir() {
                return dev.vitruvius.VitruviusPaths.configDir();
            }

            @Override
            public Path schematicsDir() {
                return dev.vitruvius.VitruviusPaths.schematicsDir();
            }

            @Override
            public Path remap(Path path) {
                return dev.vitruvius.VitruviusPaths.remapLegacy(path);
            }

            @Override
            public Vec3i playerPos() {
                BlockPos p = Compat.playerBlockPos();
                return p == null ? Vec3i.ZERO : new Vec3i(p.getX(), p.getY(), p.getZ());
            }
        });
        VitruviusPlacementPort port = VitruviusPlacementPort.shared();
        core = new ReconcileCore(port, SchematicInfo.shared(), LasmCache.shared(), dev.vitruvius.VitruviusPaths.schematicsDir());
        pm.setCloseHook(core::release);
        core.setLooseCache(dev.vitruvius.VitruviusPaths.configDir().resolve("editor-loose"));
        dev.vitruvius.api.ObjectTypes.setSceneSource(() -> pm == null ? null : pm.scene());
        dev.vitruvius.api.ObjectTypes.setEnvSource(scene -> core == null || scene == null ? null : core.boundsEnv(scene));
        pm.setHistoryHook(dev.vitruvius.LiskovHistory::onSaved);   // versions in Liskov's explorer
        dev.vitruvius.LiskovHistory.listen(pm);
    }

    /** The open projects and Loose of the world the player is in (empty before the world is entered). */
    public static ProjectManager projects() {
        init();
        return pm;
    }

    /** The editor's scene while the reconciler runs, else null. Does not start anything (unlike {@link #projects()}). */
    public static dev.vitruvius.editor.core.Scene sceneIfActive() {
        return active() && pm != null ? pm.scene() : null;
    }

    /** Whom to tell about placements moved outside the editor (the undo stack). */
    public static void setDriftListener(DriftListener l) {
        init();
        core.setListener(l);
    }

    /** Local view: only these owners stay placed (null = all). Runtime only; see {@link ReconcileCore#setLocalView}. */
    public static void setLocalView(java.util.Set<java.util.UUID> owners) {
        init();
        core.setLocalView(owners);
    }

    /** Reload: the next pass reads every linked {@code .lasm} again. */
    public static void reloadLinks() {
        init();
        core.reloadLinks();
    }

    /** The planning half of the reconciler (null before the first tick): the cells of the last pass, for Syncmatica. */
    public static ReconcileCore core() {
        return core;
    }

    /** Whether the reconciler runs (a world is entered and nothing failed). */
    public static boolean active() {
        return ready && !failed;
    }

    public static void tick(Minecraft mc) {
        if (mc.level == null || mc.player == null) return;
        init();
        tick++;
        String world = worldKey(mc), dim = dimKey(mc);
        if (mc.level != lastLevel) {
            lastLevel = mc.level;
            if (ready && world.equals(pm.world())) {
                // another dimension of the same world: Litematica keeps its placements, but their chunks need a rebuild
                core.scheduleFullRebuild(tick + 40, tick + 200);
            } else {
                ready = false;
                failed = false;
                sinceJoin = 0;
            }
        }
        if (failed) return;
        if (!ready) {
            if (++sinceJoin < JOIN_GRACE) return;
            enter(world, dim);
            return;
        }
        pm.setDimension(dim);
        try {
            long tStart = System.nanoTime();
            var perf = dev.vitruvius.perf.PerfMonitor.get();
            LiveScene live = LiveScene.shared();
            final ReconcileCore.Result[] resultHolder = new ReconcileCore.Result[1];
            final boolean[] needRulesHolder = new boolean[1];
            final int nodeCount = pm.scene().allNodes().size();
            live.batchUpdates(() -> {
                ReconcileCore.Result res = core.reconcile(pm.scene(), world, dim, tick);
                resultHolder[0] = res;
                boolean dirty = res != null && (res.created() > 0 || res.updated() > 0 || res.removed() > 0 || res.adopted() > 0);
                boolean need = dirty || lastNodeCount != nodeCount || baseOwners.isEmpty() || (tick - lastRulesSyncTick >= 20);
                needRulesHolder[0] = need;
                if (need) {
                    syncLiveSceneRules();
                }
            });
            live.drainEmphasis();
            ManagedPlacements.publish(core.managedIds());
            dev.vitruvius.editor.sync.LiskovShare.get().tick(pm.scene());
            pm.tick();
            if (needRulesHolder[0]) {
                publishOwners();
                lastNodeCount = nodeCount;
                lastRulesSyncTick = tick;
            }
            saveRuntime(false);
            long durNs = System.nanoTime() - tStart;
            ReconcileCore.Result res = resultHolder[0];
            boolean dirty = res != null && (res.created() > 0 || res.updated() > 0 || res.removed() > 0 || res.adopted() > 0);
            perf.incCounter(dev.vitruvius.perf.PerfCounter.RECONCILE_PASSES);
            if (dirty) perf.incCounter(dev.vitruvius.perf.PerfCounter.RECONCILE_DIRTY_PASSES);
            perf.setCounter(dev.vitruvius.perf.PerfCounter.SCENE_NODES, nodeCount);
            perf.setCounter(dev.vitruvius.perf.PerfCounter.LIVE_PLACEMENTS, live.placements().size());
            perf.setCounter(dev.vitruvius.perf.PerfCounter.LIVE_SECTIONS, live.populatedSections().size());
            if (durNs >= 2_000_000L || perf.isTracing()) {
                int units = res == null ? 0 : res.created() + res.updated() + res.removed();
                perf.recordEvent("reconcile", dirty ? "reconcile (dirty)" : "reconcile (clean)", tStart, durNs, units);
            }
        } catch (Throwable t) {
            fail("reconcile", t);
        }
    }

    /** Leaving the world: saves the projects. Placements stay (Litematica saves them with the world). */
    public static void onDisconnect() {
        if (pm == null) return;
        try {
            if (ready && !failed) saveRuntime(true);
            leftWorld = pm.world();
            pm.leaveWorld();
        } catch (Throwable t) {
            System.out.println("[Vitruvius] cannot save the projects: " + t);
        }
        if (core != null) core.reset();
        LiveScene.shared().clear();
        SchematicCache.shared().clear();
        SchematicInfo.shared().clear();
        dev.vitruvius.editor.assets.AssetBrowserWindow.disposeCache();
        ready = false;
        failed = false;
        lastLevel = null;
        sinceJoin = 0;
        baseOwners = Map.of();
        copyParents = Map.of();
        lastNodeCount = -1;
        lastRulesSyncTick = -100;
    }

    private static void enter(String world, String dim) {
        try {
            VitruviusPlacementPort port = VitruviusPlacementPort.shared();
            // the scene was cleared on disconnect: bring this world's placements back, or forget another world's
            if (world.equals(leftWorld)) port.restoreScene();
            else port.forgetMissing();
            leftWorld = null;
            Set<String> ids = port.allHashIds();
            pm.enterWorld(world, dim, ids, id -> infoOf(port.read(id)));
            core.reset();
            lastRuntime = RuntimeStore.read(runtimeFile(world));
            core.restoreRuntime(lastRuntime);
            core.scheduleFullRebuild(tick + 40, tick + 200);
            lastNodeCount = -1;
            lastRulesSyncTick = -100;
            ready = true;
        } catch (Throwable t) {
            fail("entering the world", t);
        }
    }

    private static Migration1x.PlacementInfo infoOf(PlacementState s) {
        if (s == null) return null;
        String file = s.file() == null ? "" : s.file().toString().replace('\\', '/');
        return new Migration1x.PlacementInfo(s.name(), file, s.origin(), s.rot(), s.mirror());
    }

    private static void fail(String what, Throwable t) {
        failed = true;
        ready = false;
        baseOwners = Map.of();
        copyParents = Map.of();
        String msg = what + ": " + t;
        if (!msg.equals(reportedFailure)) {
            reportedFailure = msg;
            System.out.println("[Vitruvius] editor reconciler stopped (" + msg + "); the 1.x behaviour continues");
            t.printStackTrace();
        }
    }

    // ------------------------------------------------------------------------------------------ world identity

    /** A key for the world: the save's name in single player, the address on a server. */
    static String worldKey(Minecraft mc) {
        var sp = mc.getSingleplayerServer();
        if (sp != null) return "sp:" + sp.getWorldData().getLevelName();
        var server = mc.getCurrentServer();
        if (server != null) return "mp:" + server.ip;
        return "other";
    }

    static String dimKey(Minecraft mc) {
        return mc.level.dimension().identifier().toString();
    }

    // ------------------------------------------------------------------------------------------ ownership

    private static void publishOwners() {
        Map<String, ObjectNode> bases = new HashMap<>();
        Map<String, String> copies = new HashMap<>();
        for (Node n : pm.scene().allNodes()) {
            if (!(n instanceof ObjectNode o)) continue;
            String base = o.placementIds().get(ObjectNode.BASE_CELL);
            if (base == null) continue;
            bases.put(base, o);
            for (var e : o.placementIds().entrySet()) if (!e.getKey().equals(ObjectNode.BASE_CELL)) copies.put(e.getValue(), base);
        }
        baseOwners = bases;
        copyParents = copies;
    }

    private static void syncLiveSceneRules() {
        if (core == null || pm == null || pm.scene() == null) return;
        syncRules(LiveScene.shared(), core.cellRefs(), core.wireRefs());
    }

    /** Gives every placed copy its front order and Booleans. Wire objects get no rules but count as cutters. */
    static void syncRules(LiveScene live, List<ReconcileCore.CellRef> refs, List<ReconcileCore.CellRef> wires) {
        Map<UUID, List<String>> placementsByNode = new HashMap<>();
        for (List<ReconcileCore.CellRef> list : List.of(refs, wires)) {
            for (ReconcileCore.CellRef ref : list) {
                if (ref.placementId() == null) continue;
                for (Node n = ref.object(); n != null; n = n.parent()) {
                    placementsByNode.computeIfAbsent(n.id(), k -> new ArrayList<>()).add(ref.placementId());
                }
            }
        }
        for (ReconcileCore.CellRef ref : refs) {
            String pid = ref.placementId();
            if (pid == null) continue;
            LivePlacement lp = live.placement(pid);
            if (lp == null) continue;
            Node owner = ref.owner();
            int front = owner instanceof HasFront h ? h.front() : 0;
            UUID ownerId = owner != null ? owner.id() : lp.ownerId();
            List<LivePlacement.BooleanRule> rules = new ArrayList<>();
            for (Modifier m : ref.object().mods()) {
                if (m instanceof BooleanModifier bm && bm.enabled && bm.targetId != null) {
                    List<String> targets = placementsByNode.getOrDefault(bm.targetId, List.of());
                    if (!targets.isEmpty()) {
                        rules.add(new LivePlacement.BooleanRule(bm.op, targets));
                    }
                }
            }
            if (lp.frontOrder() != front
                    || !Objects.equals(lp.ownerId(), ownerId)
                    || !lp.booleans().equals(rules)) {
                live.updatePlacementRules(pid, front, ownerId, rules);
            }
        }
    }

    /** The object whose own placement this is, or null (not managed, or the editor is not running). */
    public static ObjectNode ownerOfBase(String hashId) {
        return baseOwners.get(hashId);
    }

    /** The hash id of the base placement this array copy belongs to, or null. */
    public static String baseOfCopy(String hashId) {
        return copyParents.get(hashId);
    }
}
