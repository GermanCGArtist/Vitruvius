package dev.vitruvius.dh;

import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiBlockMaterial;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiCustomRenderObjectFactory;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiCustomRenderRegister;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiRenderableBoxGroup;
import com.seibel.distanthorizons.api.interfaces.world.IDhApiLevelWrapper;
import com.seibel.distanthorizons.api.methods.events.DhApiEventRegister;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeRenderSetupEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiEventParam;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import com.seibel.distanthorizons.api.objects.math.DhApiVec3d;
import com.seibel.distanthorizons.api.objects.render.DhApiRenderableBox;
import dev.vitruvius.api.SceneGraphApi;
import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.Scene;
import dev.vitruvius.editor.ui.LayerView;
import dev.vitruvius.heavymatica.core.Box3i;
import dev.vitruvius.heavymatica.core.HeavymaticRegion;
import dev.vitruvius.heavymatica.place.HeavymaticPlacement;
import dev.vitruvius.heavymatica.place.PlacementStore;
import dev.vitruvius.heavymatica.render.HeavymaticRender;
import dev.vitruvius.heavymatica.ui.ProxySync;
import dev.vitruvius.render.ChunkHandoff;
import dev.vitruvius.render.VitruviusLayerState;
import dev.vitruvius.render.VitruviusWorldRenderer;
import dev.vitruvius.scene.LiveScene;
import dev.vitruvius.shape.mc.BlockParsing;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Synchronizes {@link LiveScene} (greedy-meshed schematics) and {@link SceneGraphApi.ResolvedHeavymatic}
 * translucent volumes with Distant Horizons' {@link IDhApiCustomRenderRegister}.
 */
final class DhSceneSync {
    private static final int REGION_SHIFT = 3; // 8x8 chunks (128x128 blocks) per DH render group
    private static final int REGION_BLOCKS = 1 << (REGION_SHIFT + 4);
    private record BuiltDhColumn(long key, List<DhApiRenderableBox> boxes, long generation) {}

    private static final Map<Long, IDhApiRenderableBoxGroup> SCHEMATIC_GROUPS = new ConcurrentHashMap<>();
    private static final Map<String, IDhApiRenderableBoxGroup> HEAVYMATIC_GROUPS = new ConcurrentHashMap<>();
    private static final ConcurrentLinkedQueue<BuiltDhColumn> READY_COLUMNS = new ConcurrentLinkedQueue<>();
    private static final AtomicLong BUILD_GEN = new AtomicLong(0L);
    private static final ExecutorService DH_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "vitruvius-dh-mesher");
        t.setDaemon(true);
        return t;
    });

    private static volatile long lastSceneVersion = -1L;
    private static volatile LayerView lastLayers;
    private static float lastOpacity = -1;
    private static IDhApiCustomRenderRegister currentRegister;
    private static volatile boolean heavymaticsDirty = true;
    private static volatile int tickCounter;

    // Throttle updateVanillaDistanceHandoff so it doesn't churn every frame while stationary
    private static double lastHandoffCamX = Double.NaN;
    private static double lastHandoffCamZ = Double.NaN;
    private static double lastHandoffRadius = -1.0;
    private static boolean lastHandoffRendering;
    private static int lastHandoffGroupCount = -1;

    private DhSceneSync() {}

    static void init() {
        LiveScene.shared().addChangeListener(() -> lastSceneVersion = -1L);
        VitruviusLayerState.shared().addListener(() -> lastLayers = null);
        PlacementStore.addListener(() -> heavymaticsDirty = true);
        HeavymaticRender.addOutlineListener(() -> heavymaticsDirty = true);

        DhApiEventRegister.on(DhApiBeforeRenderSetupEvent.class, new DhApiBeforeRenderSetupEvent() {
            @Override
            public void beforeSetup(DhApiEventParam<DhApiRenderParam> event) {
                Minecraft mc = Minecraft.getInstance();
                if (mc.level == null || event.value.clientLevelWrapper == null
                        || event.value.clientLevelWrapper.getWrappedMcObject() != mc.level) return;
                updateVanillaDistanceHandoff(mc);
            }
        });

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (mc.level == null || mc.player == null) {
                if (currentRegister != null) clearAllGroups();
                return;
            }
            if (DhApi.Delayed.worldProxy == null || DhApi.Delayed.customRenderObjectFactory == null) {
                return;
            }
            if (++tickCounter >= 10) {
                tickCounter = 0;
                sync(mc);
            }
            if (currentRegister != null && LiveScene.shared().isRenderingEnabled()
                    && !READY_COLUMNS.isEmpty()) {
                applyReadyColumns(currentRegister);
            }
        });
    }

    private static void sync(Minecraft mc) {
        long t0 = dev.vitruvius.perf.PerfMonitor.begin();
        try {
            syncInner(mc);
        } finally {
            long durNs = System.nanoTime() - t0;
            var perf = dev.vitruvius.perf.PerfMonitor.get();
            perf.record(dev.vitruvius.perf.PerfSlot.TICK_DH_SYNC, durNs, t0);
            if (durNs >= 2_000_000L || perf.isTracing()) {
                perf.recordEvent("dh", "DH sync", t0, durNs, SCHEMATIC_GROUPS.size());
            }
        }
    }

    private static void syncInner(Minecraft mc) {
        IDhApiCustomRenderRegister register = activeRenderRegister(mc);
        if (register != currentRegister) {
            clearAllGroups();
            currentRegister = register;
        }
        if (register == null) return;

        LiveScene scene = LiveScene.shared();
        LayerView layers = VitruviusLayerState.shared().read();
        if (!scene.isRenderingEnabled()) return;

        long ver = scene.version();
        float opacity = VitruviusWorldRenderer.ghostAlpha();
        boolean sceneChanged = ver != lastSceneVersion;
        boolean layersChanged = !layers.equals(lastLayers);
        if (sceneChanged || layersChanged || opacity != lastOpacity) {
            lastSceneVersion = ver;
            lastLayers = layers;
            lastOpacity = opacity;
            scheduleSchematicRebuild(register, scene, layers, opacity);
            if (sceneChanged || layersChanged) heavymaticsDirty = true;
        }
        if (heavymaticsDirty) {
            heavymaticsDirty = false;
            rebuildHeavymaticGroups(register);
        }
    }

    private static void scheduleSchematicRebuild(
            IDhApiCustomRenderRegister register,
            LiveScene scene,
            LayerView layers,
            float opacity
    ) {
        Set<Long> populated = Set.copyOf(scene.populatedSections());
        Map<Long, List<Long>> byRegion = new HashMap<>();
        for (long key : populated) {
            long region = LiveScene.sectionKey(SectionPos.x(key) >> REGION_SHIFT, 0, SectionPos.z(key) >> REGION_SHIFT);
            byRegion.computeIfAbsent(region, unused -> new ArrayList<>()).add(key);
        }
        SCHEMATIC_GROUPS.entrySet().removeIf(e -> {
            if (!byRegion.containsKey(e.getKey())) {
                register.remove(e.getValue().getId());
                return true;
            }
            return false;
        });
        invalidateHandoffCache();

        long gen = BUILD_GEN.incrementAndGet();
        READY_COLUMNS.clear();
        DH_EXECUTOR.execute(() -> {
            // Batch an 8x8 chunk region (128x128 blocks) into a single DH draw group to avoid Vulkan per-group overhead.
            Map<String, Integer> colorCache = new HashMap<>();
            for (Map.Entry<Long, List<Long>> entry : byRegion.entrySet()) {
                if (BUILD_GEN.get() != gen) return;
                long regionKey = entry.getKey();
                int rxBase = SectionPos.x(regionKey) << REGION_SHIFT;
                int rzBase = SectionPos.z(regionKey) << REGION_SHIFT;
                List<DhApiRenderableBox> regionBoxes = new ArrayList<>();
                for (long key : entry.getValue()) {
                    if (BUILD_GEN.get() != gen) return;
                    int sx = SectionPos.x(key);
                    int sy = SectionPos.y(key);
                    int sz = SectionPos.z(key);
                    int baseX = sx << 4;
                    int baseY = sy << 4;
                    int baseZ = sz << 4;
                    int localOffX = (sx - rxBase) << 4;
                    int localOffZ = (sz - rzBase) << 4;

                    // 2x2x2 downsampled 8x8x8 grid per 16x16x16 section (DH only draws far away)
                    int[] coarse = new int[DhGreedyMesher.SECTION_VOLUME];
                    boolean[] any = {false};
                    scene.forEachBlockInSection(sx, sy, sz, (wx, wy, wz, stateStr) -> {
                        if (!layers.contains(wx, wy, wz)) return;
                        int argb = colorCache.computeIfAbsent(stateStr, state -> resolveBlockColor(state, opacity));
                        if (argb == 0) return;
                        int lx = (wx - baseX) >> 1;
                        int ly = (wy - baseY) >> 1;
                        int lz = (wz - baseZ) >> 1;
                        if ((lx | ly | lz) < 0 || lx >= 8 || ly >= 8 || lz >= 8) return;
                        int idx = DhGreedyMesher.index(lx, ly, lz);
                        if (coarse[idx] == 0) {
                            coarse[idx] = argb;
                            any[0] = true;
                        }
                    });
                    if (!any[0]) continue;

                    List<DhGreedyMesher.Box> merged = DhGreedyMesher.mesh(0, 0, 0, coarse);
                    for (DhGreedyMesher.Box b : merged) {
                        Color col = new Color(b.argb(), true);
                        // Inset slightly (0.06 blocks) so already-built DH terrain LODs sit cleanly in front without z-fighting
                        double eps = 0.06;
                        double minX = localOffX + b.minX() * 2.0 + eps;
                        double minY = baseY + b.minY() * 2.0 + eps;
                        double minZ = localOffZ + b.minZ() * 2.0 + eps;
                        double maxX = localOffX + b.maxX() * 2.0 - eps;
                        double maxY = baseY + b.maxY() * 2.0 - eps;
                        double maxZ = localOffZ + b.maxZ() * 2.0 - eps;
                        EDhApiBlockMaterial mat = col.getAlpha() < 255 ? EDhApiBlockMaterial.WATER : EDhApiBlockMaterial.STONE;
                        regionBoxes.add(new DhApiRenderableBox(
                                new DhApiVec3d(minX, minY, minZ),
                                new DhApiVec3d(maxX, maxY, maxZ),
                                col,
                                mat
                        ));
                    }
                }
                READY_COLUMNS.add(new BuiltDhColumn(regionKey, regionBoxes, gen));
            }
        });
    }

    private static void applyReadyColumns(IDhApiCustomRenderRegister register) {
        IDhApiCustomRenderObjectFactory factory = DhApi.Delayed.customRenderObjectFactory;
        if (factory == null) return;
        long gen = BUILD_GEN.get();
        int budget = 32;
        boolean changed = false;
        BuiltDhColumn built;
        while (budget-- > 0 && (built = READY_COLUMNS.poll()) != null) {
            if (built.generation() != gen) continue;
            IDhApiRenderableBoxGroup old = SCHEMATIC_GROUPS.remove(built.key());
            if (old != null) {
                register.remove(old.getId());
                changed = true;
            }
            if (built.boxes().isEmpty()) continue;
            IDhApiRenderableBoxGroup group = factory.createRelativePositionedGroup(
                    "vitruvius:schematic_region",
                    new DhApiVec3d(SectionPos.x(built.key()) << (REGION_SHIFT + 4), 0, SectionPos.z(built.key()) << (REGION_SHIFT + 4)),
                    built.boxes()
            );
            group.setSkyLight(15);
            group.setBlockLight(0);
            register.add(group);
            SCHEMATIC_GROUPS.put(built.key(), group);
            changed = true;
        }
        if (changed) invalidateHandoffCache();
    }

    private static void rebuildHeavymaticGroups(IDhApiCustomRenderRegister register) {
        for (IDhApiRenderableBoxGroup g : HEAVYMATIC_GROUPS.values()) {
            register.remove(g.getId());
        }
        HEAVYMATIC_GROUPS.clear();
        invalidateHandoffCache();

        IDhApiCustomRenderObjectFactory factory = DhApi.Delayed.customRenderObjectFactory;
        if (factory == null || !HeavymaticRender.showOutlines()) return;

        Map<Long, List<DhApiRenderableBox>> byRegion = new HashMap<>();

        // 1. All enabled Heavymatic placements (base placements) with their exact region colors
        for (HeavymaticPlacement p : PlacementStore.renderables()) {
            if (!p.enabled() || !p.cutaway().showsWireframe()) continue;
            for (HeavymaticRegion r : p.spec().regions()) {
                if (!p.isRegionVisible(r.name())) continue;
                List<Box3i> worldBoxes = p.worldBoxes(r.name());
                if (worldBoxes.isEmpty()) continue;
                int rgb = r.color() != 0 ? r.color() : r.role().defaultColor();
                Color col = new Color((rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF, 110);
                for (Box3i b : worldBoxes) {
                    bucketHeavymaticBox(byRegion, b.minX(), b.minY(), b.minZ(), b.maxX() + 1.0, b.maxY() + 1.0, b.maxZ() + 1.0, col);
                }
            }
        }

        // 2. Editor array copies of linked heavymatics
        for (ProxySync.CopyBoxes copy : ProxySync.arrayCopyBoxes()) {
            if (copy.boxes().isEmpty()) continue;
            int rgb = copy.rgb();
            Color col = new Color((rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF, 110);
            for (Box3i b : copy.boxes()) {
                bucketHeavymaticBox(byRegion, b.minX(), b.minY(), b.minZ(), b.maxX() + 1.0, b.maxY() + 1.0, b.maxZ() + 1.0, col);
            }
        }

        // 3. Embedded-spec workbench heavymatics (not backed by PlacementStore)
        EditorSession session = EditorSession.get();
        if (session != null) {
            Scene scene = session.scene();
            if (scene != null) {
                List<UUID> roots = new ArrayList<>();
                for (Node n : scene.roots()) roots.add(n.id());
                if (!roots.isEmpty()) {
                    SceneGraphApi.ResolvedBundle bundle = SceneGraphApi.resolve(scene, session.boundsEnv(), null, null, roots);
                    for (SceneGraphApi.ResolvedHeavymatic hm : bundle.heavymatics()) {
                        if (hm.hidden() || hm.worldBoxes().isEmpty()) continue;
                        Node node = scene.byId(hm.sourceNodeId());
                        if (node instanceof dev.vitruvius.editor.core.ExternalNode ext && ext.data().has("placementId")
                                && !ext.data().get("placementId").getAsString().isBlank()) {
                            continue; // already covered by PlacementStore + ProxySync.arrayCopyBoxes() above
                        }
                        Color roleColor = heavymaticColor(hm.role());
                        for (int[] b : hm.worldBoxes()) {
                            bucketHeavymaticBox(byRegion, b[0], b[1], b[2], b[3] + 1.0, b[4] + 1.0, b[5] + 1.0, roleColor);
                        }
                    }
                }
            }
        }

        for (var entry : byRegion.entrySet()) {
            long regionKey = entry.getKey();
            String key = "r:" + SectionPos.x(regionKey) + "," + SectionPos.z(regionKey);
            addHeavymaticGroup(register, factory, key, entry.getValue());
        }
        invalidateHandoffCache();
    }

    private static void bucketHeavymaticBox(
            Map<Long, List<DhApiRenderableBox>> byRegion,
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ,
            Color col
    ) {
        int cx = (int) Math.floor((minX + maxX) * 0.5);
        int cz = (int) Math.floor((minZ + maxZ) * 0.5);
        long regionKey = LiveScene.sectionKey(cx >> (REGION_SHIFT + 4), 0, cz >> (REGION_SHIFT + 4));
        byRegion.computeIfAbsent(regionKey, unused -> new ArrayList<>()).add(new DhApiRenderableBox(
                new DhApiVec3d(minX, minY, minZ),
                new DhApiVec3d(maxX, maxY, maxZ),
                col,
                EDhApiBlockMaterial.WATER
        ));
    }

    private static void invalidateHandoffCache() {
        lastHandoffCamX = Double.NaN;
        lastHandoffCamZ = Double.NaN;
        lastHandoffGroupCount = -1;
    }

    private static void addHeavymaticGroup(
            IDhApiCustomRenderRegister register,
            IDhApiCustomRenderObjectFactory factory,
            String key,
            List<DhApiRenderableBox> boxes
    ) {
        IDhApiRenderableBoxGroup group = factory.createAbsolutePositionedGroup("vitruvius:heavymatic", boxes);
        group.setSkyLight(15);
        group.setBlockLight(15);
        register.add(group);
        HEAVYMATIC_GROUPS.put(key, group);
    }

    private static void updateVanillaDistanceHandoff(Minecraft mc) {
        Vec3 camera = mc.gameRenderer.mainCamera().position();
        ChunkHandoff handoff = VitruviusWorldRenderer.chunkHandoff(mc, camera);
        boolean rendering = LiveScene.shared().isRenderingEnabled();
        int groupCount = SCHEMATIC_GROUPS.size() + HEAVYMATIC_GROUPS.size();
        if (rendering == lastHandoffRendering
                && handoff.radius() == lastHandoffRadius
                && groupCount == lastHandoffGroupCount
                && !Double.isNaN(lastHandoffCamX)) {
            double dx = camera.x - lastHandoffCamX;
            double dz = camera.z - lastHandoffCamZ;
            if (dx * dx + dz * dz < 16.0) return; // < 4 blocks moved
        }
        lastHandoffCamX = camera.x;
        lastHandoffCamZ = camera.z;
        lastHandoffRadius = handoff.radius();
        lastHandoffRendering = rendering;
        lastHandoffGroupCount = groupCount;

        double handoffThreshold = Math.max(0.0, handoff.radius() - 32.0);
        double handoffThresholdSq = handoffThreshold * handoffThreshold;
        for (Map.Entry<Long, IDhApiRenderableBoxGroup> entry : SCHEMATIC_GROUPS.entrySet()) {
            long regionKey = entry.getKey();
            double cx = SectionPos.x(regionKey) * (double) REGION_BLOCKS + (REGION_BLOCKS * 0.5);
            double cz = SectionPos.z(regionKey) * (double) REGION_BLOCKS + (REGION_BLOCKS * 0.5);
            double dx = cx - camera.x;
            double dz = cz - camera.z;
            boolean active = rendering && (dx * dx + dz * dz) >= handoffThresholdSq;
            if (entry.getValue().isActive() != active) {
                entry.getValue().setActive(active);
            }
        }

        double handoffBlocks = Math.max(32.0, (mc.options.renderDistance().get() + 1) * 16.0);
        double handoffSq = handoffBlocks * handoffBlocks;
        for (IDhApiRenderableBoxGroup group : HEAVYMATIC_GROUPS.values()) {
            if (group.isEmpty()) continue;
            DhApiRenderableBox first = group.get(0);
            double cx = (first.minPos.x + first.maxPos.x) * 0.5;
            double cz = (first.minPos.z + first.maxPos.z) * 0.5;
            double dx = cx - camera.x;
            double dz = cz - camera.z;
            boolean active = rendering && dx * dx + dz * dz >= handoffSq;
            if (group.isActive() != active) group.setActive(active);
        }
    }

    private static void clearAllGroups() {
        if (currentRegister != null) {
            for (IDhApiRenderableBoxGroup g : SCHEMATIC_GROUPS.values()) currentRegister.remove(g.getId());
            for (IDhApiRenderableBoxGroup g : HEAVYMATIC_GROUPS.values()) currentRegister.remove(g.getId());
            currentRegister = null;
            BUILD_GEN.incrementAndGet();
        }
        READY_COLUMNS.clear();
        SCHEMATIC_GROUPS.clear();
        HEAVYMATIC_GROUPS.clear();
        lastSceneVersion = -1L;
        heavymaticsDirty = true;
        invalidateHandoffCache();
    }

    private static IDhApiCustomRenderRegister activeRenderRegister(Minecraft mc) {
        if (!DhApi.Delayed.worldProxy.worldLoaded()) return null;
        try {
            // The integrated server lists its server wrappers, so start with DH's client-side view.
            if (mc.hasSingleplayerServer()) {
                IDhApiLevelWrapper wrapper = DhApi.Delayed.worldProxy.getSinglePlayerLevel();
                return wrapper != null && wrapper.getWrappedMcObject() == mc.level ? wrapper.getRenderRegister() : null;
            }
            for (IDhApiLevelWrapper wrapper : DhApi.Delayed.worldProxy.getAllLoadedLevelWrappers()) {
                if (wrapper.getWrappedMcObject() == mc.level) return wrapper.getRenderRegister();
            }
        } catch (IllegalStateException ignored) {
            // DH can unload its world while switching dimensions or disconnecting.
        }
        return null;
    }

    private static int resolveBlockColor(String stateStr, float opacity) {
        BlockState state = BlockParsing.parse(stateStr);
        if (state == null || state.isAir()) return 0;
        String id = stateStr.toLowerCase(java.util.Locale.ROOT);
        int col = state.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).col;
        int alpha = 255;
        if (id.contains("glass")) {
            if (col == 0) col = 0xC8E6F5;
            alpha = 0x88;
        } else if (id.contains("ice")) {
            if (col == 0) col = 0x9AD0FF;
            alpha = 0xB0;
        } else if (id.contains("water")) {
            col = 0x3F76E4;
            alpha = 0x90;
        }
        if (col == 0) col = 0x9AA4B0;
        if (VitruviusWorldRenderer.usesGhostTint(opacity)) {
            int r = Math.round(((col >> 16) & 0xFF) * 0.90f);
            int g = Math.round(((col >> 8) & 0xFF) * 0.96f);
            col = (r << 16) | (g << 8) | (col & 0xFF);
            alpha = Math.round(alpha * opacity);
        }
        return (alpha << 24) | (col & 0xFFFFFF);
    }

    private static Color heavymaticColor(String role) {
        if ("PROTECT".equalsIgnoreCase(role)) {
            return new Color(59, 130, 246, 110);
        }
        if ("DIG".equalsIgnoreCase(role)) {
            return new Color(239, 68, 68, 110);
        }
        return new Color(34, 211, 238, 110);
    }
}
