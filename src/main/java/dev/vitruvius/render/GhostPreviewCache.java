package dev.vitruvius.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.editor.ui.LayerView;
import dev.vitruvius.editor.workbench.SceneOutput;
import dev.vitruvius.editor.workbench.SignTextData;
import dev.vitruvius.scene.LivePlacement;
import dev.vitruvius.scene.LiveScene;
import dev.vitruvius.schematic.BlockPaletteGrid;
import dev.vitruvius.schematic.Schematic;
import dev.vitruvius.schematic.SchematicCache;
import dev.vitruvius.schematic.SchematicRegion;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.nbt.CompoundTag;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Bounded off-thread LRU cache (max {@value #MAX_PREVIEWS} assets) of persistent RenderPearl GPU
 * section meshes for live drag/placement ghost previews ({@code .litematic}, {@code .schem},
 * {@code .nbt}, {@code .lasm}, and HDA definitions) plus per-gesture moving-owner subsets of mixed
 * chunk sections.
 *
 * <p>All GPU buffers are closed cleanly on LRU eviction and on {@link #invalidateAll()} (called on
 * {@code ClientPlayConnectionEvents.DISCONNECT}).
 */
public final class GhostPreviewCache {
    public static final int MAX_PREVIEWS = 4;
    public static final int MAX_MIXED_SECTIONS = 16;
    private static final long MAX_PREVIEW_BLOCKS = 65_536L;
    private static final long MAX_PREVIEW_VOLUME = 512_000L;
    private static final int MAX_PREVIEW_SECTIONS = 128;

    private static final GhostPreviewCache SHARED = new GhostPreviewCache();

    public static GhostPreviewCache shared() {
        return SHARED;
    }

    /** Uploaded preview asset ready for zero-rebuild Matrix4f GPU draws. */
    public static final class PreviewAsset implements AutoCloseable {
        public final String key;
        public final Vec3i size;
        public final boolean tooLarge;
        public final String error;
        public final List<SectionMeshCache.GpuSection> sections;

        PreviewAsset(String key, Vec3i size, boolean tooLarge, String error, List<SectionMeshCache.GpuSection> sections) {
            this.key = key;
            this.size = size;
            this.tooLarge = tooLarge;
            this.error = error;
            this.sections = sections;
        }

        public boolean ready() {
            return error == null && !tooLarge && !sections.isEmpty();
        }

        @Override
        public void close() {
            for (SectionMeshCache.GpuSection s : sections) {
                s.close();
            }
        }
    }

    /** Uploaded subset of a single mixed chunk section for moving owners during a gizmo drag. */
    public static final class MixedSection implements AutoCloseable {
        public final String key;
        public final SectionMeshCache.GpuSection section;

        MixedSection(String key, SectionMeshCache.GpuSection section) {
            this.key = key;
            this.section = section;
        }

        @Override
        public void close() {
            if (section != null) section.close();
        }
    }

    private record PendingAssetBuild(
            String key,
            Vec3i size,
            boolean tooLarge,
            String error,
            List<PendingSection> sections
    ) {}

    private record PendingSection(
            long key,
            int sx, int sy, int sz,
            SectionMeshCache.CpuLayer solid,
            SectionMeshCache.CpuLayer cutout,
            SectionMeshCache.CpuLayer translucent,
            List<LiveScene.SectionSign> signs
    ) {}

    private record PendingMixedBuild(String key, PendingSection section) {}

    private final GhostTransformMath.LruCache<String, PreviewAsset> assets =
            new GhostTransformMath.LruCache<>(MAX_PREVIEWS, (k, v) -> v.close());
    private final GhostTransformMath.LruCache<String, MixedSection> mixedSections =
            new GhostTransformMath.LruCache<>(MAX_MIXED_SECTIONS, (k, v) -> v.close());

    private final Set<String> inFlightAssets = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Set<String> inFlightMixed = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final ConcurrentLinkedQueue<PendingAssetBuild> pendingAssets = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<PendingMixedBuild> pendingMixed = new ConcurrentLinkedQueue<>();
    private final Map<String, Vec3i> knownSizes = new java.util.concurrent.ConcurrentHashMap<>();

    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "vitruvius-ghost-builder");
        t.setDaemon(true);
        return t;
    });

    private volatile boolean pendingClear;
    private volatile long lastSceneVersion = -1L;

    private GhostPreviewCache() {}

    /** Builds a cache key incorporating path, modification time, and file size. */
    public static String keyFor(Path file) {
        if (file == null) return null;
        Path norm = file.toAbsolutePath().normalize();
        long mtime = 0L, size = 0L;
        try {
            mtime = Files.getLastModifiedTime(norm).toMillis();
            size = Files.size(norm);
        } catch (IOException ignored) {}
        return norm + "@" + mtime + ":" + size;
    }

    /** Returns the cached bounding size of {@code file} if already evaluated off-thread, else {@code null}. */
    public Vec3i knownSize(Path file) {
        String key = keyFor(file);
        return key == null ? null : knownSizes.get(key);
    }

    /** Clears all cached GPU preview buffers on the render thread. */
    public void invalidateAll() {
        pendingClear = true;
        pendingAssets.clear();
        pendingMixed.clear();
        knownSizes.clear();
    }

    /** Canonical collision-free cache key for a mixed-section moving-owner subset. */
    static String mixedSectionKey(long sceneVersion, int sx, int sy, int sz, Set<UUID> movingOwners) {
        StringBuilder sb = new StringBuilder(64);
        sb.append(sceneVersion).append(':').append(sx).append(',').append(sy).append(',').append(sz).append(':');
        if (movingOwners != null && !movingOwners.isEmpty()) {
            List<String> ids = new ArrayList<>(movingOwners.size());
            for (UUID id : movingOwners) {
                if (id != null) ids.add(id.toString());
            }
            ids.sort(String::compareTo);
            for (int i = 0; i < ids.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(ids.get(i));
            }
        }
        return sb.toString();
    }
    /** Clears cached mixed boundary sections (e.g. when a gizmo drag ends or scene changes). */
    public void clearMixed() {
        pendingMixed.clear();
        mixedSections.clear();
    }

    /**
     * Render-thread entry point: uploads completed off-thread builds and returns the cached
     * {@link PreviewAsset} for {@code file}, or {@code null} while it is building off-thread.
     */
    public PreviewAsset getOrRequest(Path file) {
        flushPending();
        if (file == null) return null;
        String key = keyFor(file);
        if (key == null) return null;
        PreviewAsset existing = assets.get(key);
        if (existing != null) return existing;
        if (inFlightAssets.add(key)) {
            Path target = file.toAbsolutePath().normalize();
            executor.execute(() -> buildAsset(key, target));
        }
        return null;
    }

    /**
     * Render-thread entry point for a mixed chunk section (containing both moving and stationary
     * owners) during an active transform preview.
     */
    public SectionMeshCache.GpuSection getOrRequestMixed(
            int sx, int sy, int sz,
            Set<UUID> movingOwners,
            LiveScene scene,
            LayerView layers
    ) {
        flushPending();
        long sver = scene.version();
        if (sver != lastSceneVersion) {
            lastSceneVersion = sver;
            mixedSections.clear();
            pendingMixed.clear();
        }
        String key = mixedSectionKey(sver, sx, sy, sz, movingOwners);
        MixedSection cached = mixedSections.get(key);
        if (cached != null) return cached.section;
        if (inFlightMixed.add(key)) {
            Set<UUID> ownersCopy = Set.copyOf(movingOwners);
            executor.execute(() -> buildMixed(key, sx, sy, sz, ownersCopy, scene, layers));
        }
        return null;
    }

    /** Uploads pending off-thread builds into persistent RenderPearl GPU buffers. */
    public void flushPending() {
        if (pendingClear) {
            pendingClear = false;
            assets.clear();
            mixedSections.clear();
            lastSceneVersion = -1L;
        }
        GpuDevice device = RenderSystem.tryGetDevice();
        if (device == null) return;

        PendingAssetBuild pb;
        while ((pb = pendingAssets.poll()) != null) {
            List<SectionMeshCache.GpuSection> gpuSections = new ArrayList<>(pb.sections().size());
            for (PendingSection ps : pb.sections()) {
                SectionMeshCache.GpuSection gs = uploadSection(device, "ghost", ps);
                if (gs.hasBlocks() || !gs.signs.isEmpty()) {
                    gpuSections.add(gs);
                } else {
                    gs.close();
                }
            }
            assets.put(pb.key(), new PreviewAsset(pb.key(), pb.size(), pb.tooLarge(), pb.error(), List.copyOf(gpuSections)));
        }

        PendingMixedBuild pm;
        while ((pm = pendingMixed.poll()) != null) {
            SectionMeshCache.GpuSection gs = uploadSection(device, "ghost-mix", pm.section());
            mixedSections.put(pm.key(), new MixedSection(pm.key(), gs));
        }
    }

    private static SectionMeshCache.GpuSection uploadSection(GpuDevice device, String prefix, PendingSection ps) {
        SectionMeshCache.GpuSection gs = new SectionMeshCache.GpuSection(ps.key(), ps.sx(), ps.sy(), ps.sz());
        gs.replaceBlocks(
                SectionMeshCache.uploadLayer(device, prefix + "-s", ps.sx(), ps.sy(), ps.sz(), ps.solid()),
                SectionMeshCache.uploadLayer(device, prefix + "-c", ps.sx(), ps.sy(), ps.sz(), ps.cutout()),
                SectionMeshCache.uploadLayer(device, prefix + "-t", ps.sx(), ps.sy(), ps.sz(), ps.translucent())
        );
        gs.signs = ps.signs();
        return gs;
    }

    private void buildAsset(String key, Path file) {
        try {
            Schematic schematic = loadSchematic(file);
            if (schematic == null || schematic.sizeX() <= 0 || schematic.sizeY() <= 0 || schematic.sizeZ() <= 0) {
                pendingAssets.add(new PendingAssetBuild(key, new Vec3i(1, 1, 1), false, "Empty preview", List.of()));
                return;
            }
            Vec3i size = new Vec3i(schematic.sizeX(), schematic.sizeY(), schematic.sizeZ());
            knownSizes.put(key, size);

            if (schematic.totalVolume() > MAX_PREVIEW_VOLUME || schematic.totalBlocks() > MAX_PREVIEW_BLOCKS) {
                pendingAssets.add(new PendingAssetBuild(key, size, true, null, List.of()));
                return;
            }

            LiveScene temp = new LiveScene();
            temp.putPlacement(new LivePlacement(
                    "ghost-preview", "preview", file, schematic,
                    dev.vitruvius.editor.core.Transform.IDENTITY, true, true, 0, null, List.of(), Set.of()));

            Set<Long> populated = temp.populatedSections();
            if (populated.size() > MAX_PREVIEW_SECTIONS) {
                pendingAssets.add(new PendingAssetBuild(key, size, true, null, List.of()));
                return;
            }

            VertexFormat format = RenderTypes.solidMovingBlock().format();
            List<PendingSection> built = new ArrayList<>(populated.size());
            for (long sk : populated) {
                int sx = net.minecraft.core.SectionPos.x(sk);
                int sy = net.minecraft.core.SectionPos.y(sk);
                int sz = net.minecraft.core.SectionPos.z(sk);
                SectionMeshBuilder.SectionMesh mesh = SectionMeshBuilder.buildBlocks(sx, sy, sz, temp, LayerView.all());
                SectionMeshCache.CpuLayer solid = SectionMeshCache.packQuads(sx, sy, sz, mesh.solid(), format);
                SectionMeshCache.CpuLayer cutout = SectionMeshCache.packQuads(sx, sy, sz, mesh.cutout(), format);
                SectionMeshCache.CpuLayer translucent = SectionMeshCache.packQuads(sx, sy, sz, mesh.translucent(), format);
                List<LiveScene.SectionSign> signs = temp.signLabelsInSection(sx, sy, sz);
                if (!solid.isEmpty() || !cutout.isEmpty() || !translucent.isEmpty() || !signs.isEmpty()) {
                    built.add(new PendingSection(sk, sx, sy, sz, solid, cutout, translucent, signs));
                }
            }
            pendingAssets.add(new PendingAssetBuild(key, size, false, null, built));
        } catch (Throwable t) {
            pendingAssets.add(new PendingAssetBuild(key, new Vec3i(1, 1, 1), false, t.getMessage(), List.of()));
        } finally {
            inFlightAssets.remove(key);
        }
    }

    private void buildMixed(
            String key,
            int sx, int sy, int sz,
            Set<UUID> movingOwners,
            LiveScene scene,
            LayerView layers
    ) {
        try {
            Box secBox = new Box(
                    new Vec3i(sx << 4, sy << 4, sz << 4),
                    new Vec3i((sx << 4) + 16, (sy << 4) + 16, (sz << 4) + 16)
            );
            LiveScene temp = new LiveScene();
            List<LivePlacement> subset = new ArrayList<>();
            for (LivePlacement p : scene.placements()) {
                if (!p.isActive() || !movingOwners.contains(p.ownerId())) continue;
                if (p.worldBox().intersect(secBox).isPresent()) {
                    subset.add(p);
                }
            }
            temp.replaceAll(subset);
            VertexFormat format = RenderTypes.solidMovingBlock().format();
            SectionMeshBuilder.SectionMesh mesh = SectionMeshBuilder.buildBlocks(sx, sy, sz, temp, layers);
            SectionMeshCache.CpuLayer solid = SectionMeshCache.packQuads(sx, sy, sz, mesh.solid(), format);
            SectionMeshCache.CpuLayer cutout = SectionMeshCache.packQuads(sx, sy, sz, mesh.cutout(), format);
            SectionMeshCache.CpuLayer translucent = SectionMeshCache.packQuads(sx, sy, sz, mesh.translucent(), format);
            List<LiveScene.SectionSign> signs = temp.signLabelsInSection(sx, sy, sz);
            pendingMixed.add(new PendingMixedBuild(key, new PendingSection(
                    LiveScene.sectionKey(sx, sy, sz), sx, sy, sz, solid, cutout, translucent, signs)));
        } catch (Throwable ignored) {
            // Fall back silently to wireframe outline
        } finally {
            inFlightMixed.remove(key);
        }
    }

    private static Schematic loadSchematic(Path file) throws IOException {
        String lower = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (lower.endsWith(".lasm")) {
            AssemblyIo.Lasm lasm = AssemblyIo.read(file);
            if (lasm.graph != null) {
                return SceneOutput.evaluateToSchematic(file, lasm, Map.of());
            }
            return null;
        }
        return SchematicCache.shared().getOrNull(file);
    }
}
