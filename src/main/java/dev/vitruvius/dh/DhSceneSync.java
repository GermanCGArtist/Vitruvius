package dev.vitruvius.dh;

import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiBlockMaterial;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiCustomRenderObjectFactory;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiCustomRenderRegister;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiRenderableBoxGroup;
import com.seibel.distanthorizons.api.interfaces.world.IDhApiLevelWrapper;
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
import dev.vitruvius.render.VitruviusLayerState;
import dev.vitruvius.scene.LiveScene;
import dev.vitruvius.shape.mc.BlockParsing;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;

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
 * translucent volumes with Distant Horizons' {@link IDhApiCustomRenderRegister}, culling box groups
 * inside vanilla chunk render distance for a seamless handoff.
 */
final class DhSceneSync {
    private record BuiltDhSection(long key, int baseX, int baseY, int baseZ, List<DhApiRenderableBox> boxes, long generation) {}

    private static final Map<Long, IDhApiRenderableBoxGroup> SCHEMATIC_GROUPS = new ConcurrentHashMap<>();
    private static final Map<String, IDhApiRenderableBoxGroup> HEAVYMATIC_GROUPS = new ConcurrentHashMap<>();
    private static final ConcurrentLinkedQueue<BuiltDhSection> READY_SECTIONS = new ConcurrentLinkedQueue<>();
    private static final AtomicLong BUILD_GEN = new AtomicLong(0L);
    private static final ExecutorService DH_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "vitruvius-dh-mesher");
        t.setDaemon(true);
        return t;
    });

    private static volatile long lastSceneVersion = -1L;
    private static volatile LayerView lastLayers;
    private static volatile boolean heavymaticsDirty = true;
    private static volatile int tickCounter;

    private DhSceneSync() {}

    static void init() {
        LiveScene.shared().addChangeListener(() -> lastSceneVersion = -1L);
        VitruviusLayerState.shared().addListener(() -> lastLayers = null);
        PlacementStore.addListener(() -> heavymaticsDirty = true);
        HeavymaticRender.addOutlineListener(() -> heavymaticsDirty = true);

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (mc.level == null || mc.player == null) {
                clearAllGroups();
                return;
            }
            if (++tickCounter < 10) return;
            tickCounter = 0;

            if (DhApi.Delayed.worldProxy == null || DhApi.Delayed.customRenderObjectFactory == null) {
                return;
            }
            sync(mc);
        });
    }

    private static void sync(Minecraft mc) {
        IDhApiCustomRenderRegister register = activeRenderRegister();
        if (register == null) return;

        LiveScene scene = LiveScene.shared();
        LayerView layers = VitruviusLayerState.shared().read();
        boolean rendering = scene.isRenderingEnabled();

        if (!rendering) {
            for (IDhApiRenderableBoxGroup g : SCHEMATIC_GROUPS.values()) g.setActive(false);
            for (IDhApiRenderableBoxGroup g : HEAVYMATIC_GROUPS.values()) g.setActive(false);
            return;
        }

        long ver = scene.version();
        boolean sceneChanged = ver != lastSceneVersion;
        if (sceneChanged || !layers.equals(lastLayers)) {
            lastSceneVersion = ver;
            lastLayers = layers;
            scheduleSchematicRebuild(register, scene, layers);
            heavymaticsDirty = true;
        }
        if (heavymaticsDirty) {
            heavymaticsDirty = false;
            rebuildHeavymaticGroups(register);
        }

        applyReadySections(register);
        updateVanillaDistanceHandoff(mc);
    }

    private static void scheduleSchematicRebuild(
            IDhApiCustomRenderRegister register,
            LiveScene scene,
            LayerView layers
    ) {
        Set<Long> populated = Set.copyOf(scene.populatedSections());
        Set<Long> populatedRegions = new java.util.HashSet<>();
        for (long key : populated) {
            populatedRegions.add(LiveScene.sectionKey(
                    SectionPos.x(key) >> 2, SectionPos.y(key) >> 2, SectionPos.z(key) >> 2));
        }
        SCHEMATIC_GROUPS.entrySet().removeIf(e -> {
            if (!populatedRegions.contains(e.getKey())) {
                register.remove(e.getValue().getId());
                return true;
            }
            return false;
        });

        long gen = BUILD_GEN.incrementAndGet();
        READY_SECTIONS.clear();
        DH_EXECUTOR.execute(() -> {
            // Group 16x16x16 sections into 4x4x4 section regions (64x64x64 blocks) so DH issues
            // ~64x fewer instanced draw calls and uniform buffer uploads per frame.
            Map<Long, List<Long>> byRegion = new HashMap<>();
            for (long key : populated) {
                int rx = SectionPos.x(key) >> 2;
                int ry = SectionPos.y(key) >> 2;
                int rz = SectionPos.z(key) >> 2;
                long rKey = LiveScene.sectionKey(rx, ry, rz);
                byRegion.computeIfAbsent(rKey, k -> new ArrayList<>()).add(key);
            }

            Map<String, Integer> colorCache = new HashMap<>();
            for (Map.Entry<Long, List<Long>> entry : byRegion.entrySet()) {
                if (BUILD_GEN.get() != gen) return;
                long rKey = entry.getKey();
                int rBaseX = SectionPos.x(rKey) << 6;
                int rBaseY = SectionPos.y(rKey) << 6;
                int rBaseZ = SectionPos.z(rKey) << 6;

                List<DhApiRenderableBox> regionBoxes = new ArrayList<>();
                for (long key : entry.getValue()) {
                    if (BUILD_GEN.get() != gen) return;
                    int sx = SectionPos.x(key);
                    int sy = SectionPos.y(key);
                    int sz = SectionPos.z(key);
                    int baseX = sx << 4;
                    int baseY = sy << 4;
                    int baseZ = sz << 4;

                    // 2x2x2 downsampled 8x8x8 grid per 16x16x16 section (DH only draws far away)
                    int[] coarse = new int[DhGreedyMesher.SECTION_VOLUME];
                    boolean[] any = {false};
                    scene.forEachBlockInSection(sx, sy, sz, (wx, wy, wz, stateStr) -> {
                        if (!layers.contains(wx, wy, wz)) return;
                        int argb = colorCache.computeIfAbsent(stateStr, DhSceneSync::resolveBlockColor);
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
                    int offX = baseX - rBaseX;
                    int offY = baseY - rBaseY;
                    int offZ = baseZ - rBaseZ;
                    for (DhGreedyMesher.Box b : merged) {
                        int a = (b.argb() >>> 24) & 0xFF;
                        int r = (b.argb() >> 16) & 0xFF;
                        int g = (b.argb() >> 8) & 0xFF;
                        int bl = b.argb() & 0xFF;
                        // Subtle hologram translucency so DH schematic LODs are distinguishable from real DH terrain
                        int dhAlpha = Math.min(a, 195);
                        Color col = new Color(r, g, bl, dhAlpha);
                        // Inset slightly (0.06 blocks) so already-built DH terrain LODs sit cleanly in front without z-fighting
                        double eps = 0.06;
                        double minX = offX + b.minX() * 2.0 + eps;
                        double minY = offY + b.minY() * 2.0 + eps;
                        double minZ = offZ + b.minZ() * 2.0 + eps;
                        double maxX = offX + b.maxX() * 2.0 - eps;
                        double maxY = offY + b.maxY() * 2.0 - eps;
                        double maxZ = offZ + b.maxZ() * 2.0 - eps;
                        if (maxX <= minX || maxY <= minY || maxZ <= minZ) continue;
                        EDhApiBlockMaterial mat = a < 240 ? EDhApiBlockMaterial.WATER : EDhApiBlockMaterial.STONE;
                        regionBoxes.add(new DhApiRenderableBox(
                                new DhApiVec3d(minX, minY, minZ),
                                new DhApiVec3d(maxX, maxY, maxZ),
                                col,
                                mat
                        ));
                    }
                }
                READY_SECTIONS.add(new BuiltDhSection(rKey, rBaseX, rBaseY, rBaseZ, regionBoxes, gen));
            }
        });
    }

    private static void applyReadySections(IDhApiCustomRenderRegister register) {
        IDhApiCustomRenderObjectFactory factory = DhApi.Delayed.customRenderObjectFactory;
        if (factory == null) return;
        long gen = BUILD_GEN.get();
        int budget = 8;
        BuiltDhSection built;
        while (budget-- > 0 && (built = READY_SECTIONS.poll()) != null) {
            if (built.generation() != gen) continue;
            IDhApiRenderableBoxGroup old = SCHEMATIC_GROUPS.remove(built.key());
            if (old != null) {
                register.remove(old.getId());
            }
            if (built.boxes().isEmpty()) continue;
            IDhApiRenderableBoxGroup group = factory.createRelativePositionedGroup(
                    "vitruvius:schematic_section",
                    new DhApiVec3d(built.baseX(), built.baseY(), built.baseZ()),
                    built.boxes()
            );
            group.setSkyLight(15);
            group.setBlockLight(0);
            register.add(group);
            SCHEMATIC_GROUPS.put(built.key(), group);
        }
    }

    private static void rebuildHeavymaticGroups(IDhApiCustomRenderRegister register) {
        for (IDhApiRenderableBoxGroup g : HEAVYMATIC_GROUPS.values()) {
            register.remove(g.getId());
        }
        HEAVYMATIC_GROUPS.clear();

        IDhApiCustomRenderObjectFactory factory = DhApi.Delayed.customRenderObjectFactory;
        if (factory == null || !HeavymaticRender.showOutlines()) return;

        int idx = 0;
        // 1. All enabled Heavymatic placements (base placements) with their exact region colors
        for (HeavymaticPlacement p : PlacementStore.renderables()) {
            if (!p.enabled() || !p.cutaway().showsWireframe()) continue;
            for (HeavymaticRegion r : p.spec().regions()) {
                if (!p.isRegionVisible(r.name())) continue;
                List<Box3i> worldBoxes = p.worldBoxes(r.name());
                if (worldBoxes.isEmpty()) continue;
                int rgb = r.color() != 0 ? r.color() : r.role().defaultColor();
                Color col = new Color((rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF, 110);
                List<DhApiRenderableBox> boxes = new ArrayList<>(worldBoxes.size());
                for (Box3i b : worldBoxes) {
                    boxes.add(new DhApiRenderableBox(
                            new DhApiVec3d(b.minX(), b.minY(), b.minZ()),
                            new DhApiVec3d(b.maxX() + 1.0, b.maxY() + 1.0, b.maxZ() + 1.0),
                            col,
                            EDhApiBlockMaterial.WATER
                    ));
                }
                addHeavymaticGroup(register, factory, p.id() + ":" + r.name() + ":" + (idx++), boxes);
            }
        }

        // 2. Editor array copies of linked heavymatics
        for (ProxySync.CopyBoxes copy : ProxySync.arrayCopyBoxes()) {
            if (copy.boxes().isEmpty()) continue;
            int rgb = copy.rgb();
            Color col = new Color((rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF, 110);
            List<DhApiRenderableBox> boxes = new ArrayList<>(copy.boxes().size());
            for (Box3i b : copy.boxes()) {
                boxes.add(new DhApiRenderableBox(
                        new DhApiVec3d(b.minX(), b.minY(), b.minZ()),
                        new DhApiVec3d(b.maxX() + 1.0, b.maxY() + 1.0, b.maxZ() + 1.0),
                        col,
                        EDhApiBlockMaterial.WATER
                ));
            }
            addHeavymaticGroup(register, factory, "copy:" + copy.key() + ":" + (idx++), boxes);
        }

        // 3. Embedded-spec workbench heavymatics (not backed by PlacementStore)
        EditorSession session = EditorSession.get();
        if (session == null) return;
        Scene scene = session.scene();
        if (scene == null) return;

        List<UUID> roots = new ArrayList<>();
        for (Node n : scene.roots()) roots.add(n.id());
        if (roots.isEmpty()) return;

        SceneGraphApi.ResolvedBundle bundle = SceneGraphApi.resolve(scene, session.boundsEnv(), null, null, roots);
        for (SceneGraphApi.ResolvedHeavymatic hm : bundle.heavymatics()) {
            if (hm.hidden() || hm.worldBoxes().isEmpty()) continue;
            Node node = scene.byId(hm.sourceNodeId());
            if (node instanceof dev.vitruvius.editor.core.ExternalNode ext && ext.data().has("placementId")
                    && !ext.data().get("placementId").getAsString().isBlank()) {
                continue; // already covered by PlacementStore + ProxySync.arrayCopyBoxes() above
            }
            Color roleColor = heavymaticColor(hm.role());
            List<DhApiRenderableBox> boxes = new ArrayList<>(hm.worldBoxes().size());
            for (int[] b : hm.worldBoxes()) {
                boxes.add(new DhApiRenderableBox(
                        new DhApiVec3d(b[0], b[1], b[2]),
                        new DhApiVec3d(b[3] + 1.0, b[4] + 1.0, b[5] + 1.0),
                        roleColor,
                        EDhApiBlockMaterial.WATER
                ));
            }
            addHeavymaticGroup(register, factory, hm.sourceNodeId() + ":" + hm.regionName() + ":" + (idx++), boxes);
        }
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
        if (mc.player == null) return;
        double px = mc.player.getX();
        double pz = mc.player.getZ();
        // Hide DH LODs inside vanilla chunk render distance (+1 chunk margin) so they never overlap VitruviusWorldRenderer
        double handoffBlocks = Math.max(32.0, (mc.options.renderDistance().get() + 1) * 16.0);
        double handoffSq = handoffBlocks * handoffBlocks;

        for (Map.Entry<Long, IDhApiRenderableBoxGroup> entry : SCHEMATIC_GROUPS.entrySet()) {
            long rKey = entry.getKey();
            double cx = (SectionPos.x(rKey) << 6) + 32.0;
            double cz = (SectionPos.z(rKey) << 6) + 32.0;
            double dx = cx - px;
            double dz = cz - pz;
            boolean active = dx * dx + dz * dz >= handoffSq;
            if (entry.getValue().isActive() != active) {
                entry.getValue().setActive(active);
            }
        }

        for (IDhApiRenderableBoxGroup group : HEAVYMATIC_GROUPS.values()) {
            if (group.isEmpty()) continue;
            DhApiRenderableBox first = group.get(0);
            double cx = (first.minPos.x + first.maxPos.x) * 0.5;
            double cz = (first.minPos.z + first.maxPos.z) * 0.5;
            double dx = cx - px;
            double dz = cz - pz;
            group.setActive(dx * dx + dz * dz >= handoffSq);
        }
    }

    private static void clearAllGroups() {
        IDhApiCustomRenderRegister register = activeRenderRegister();
        if (register != null) {
            for (IDhApiRenderableBoxGroup g : SCHEMATIC_GROUPS.values()) register.remove(g.getId());
            for (IDhApiRenderableBoxGroup g : HEAVYMATIC_GROUPS.values()) register.remove(g.getId());
        }
        SCHEMATIC_GROUPS.clear();
        HEAVYMATIC_GROUPS.clear();
        lastSceneVersion = -1L;
        heavymaticsDirty = true;
    }

    private static IDhApiCustomRenderRegister activeRenderRegister() {
        try {
            for (IDhApiLevelWrapper wrapper : DhApi.Delayed.worldProxy.getAllLoadedLevelWrappers()) {
                IDhApiCustomRenderRegister reg = wrapper.getRenderRegister();
                if (reg != null) return reg;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static int resolveBlockColor(String stateStr) {
        BlockState state = BlockParsing.parse(stateStr);
        if (state == null || state.isAir()) return 0;
        String id = stateStr.toLowerCase(java.util.Locale.ROOT);
        int col = state.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).col;
        if (id.contains("glass")) {
            if (col == 0) col = 0xC8E6F5;
            return (0x88 << 24) | (col & 0xFFFFFF);
        }
        if (id.contains("ice")) {
            return (0xB0 << 24) | (col != 0 ? (col & 0xFFFFFF) : 0x9AD0FF);
        }
        if (id.contains("water")) {
            return (0x90 << 24) | 0x3F76E4;
        }
        if (col == 0) col = 0x9AA4B0;
        // Blend slightly toward a cool cyan-white hologram tint so schematic LODs read clearly against real DH terrain
        int r = (col >> 16) & 0xFF;
        int g = (col >> 8) & 0xFF;
        int b = col & 0xFF;
        r = (r * 4 + 140) / 5;
        g = (g * 4 + 200) / 5;
        b = (b * 4 + 255) / 5;
        int alpha = state.isSolidRender() ? 0xC8 : 0x90;
        return (alpha << 24) | (r << 16) | (g << 8) | b;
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
