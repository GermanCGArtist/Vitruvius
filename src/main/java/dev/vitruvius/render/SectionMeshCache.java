package dev.vitruvius.render;

import dev.vitruvius.editor.ui.LayerView;
import dev.vitruvius.scene.LiveScene;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.Level;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Thread-safe {@code 16x16x16} section mesh cache that rebuilds block geometry off-thread
 * whenever {@link LiveScene} or {@link VitruviusLayerState} changes, and refreshes world-diff
 * overlays on the client thread.
 */
public final class SectionMeshCache {
    private final Map<Long, SectionMeshBuilder.SectionMesh> meshes = new ConcurrentHashMap<>();
    private final Set<Long> inFlight = ConcurrentHashMap.newKeySet();
    private final Set<Long> dirtyDiffs = ConcurrentHashMap.newKeySet();
    private final ExecutorService executor = Executors.newFixedThreadPool(
            Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)),
            r -> {
                Thread t = new Thread(r, "vitruvius-mesh-builder");
                t.setDaemon(true);
                return t;
            }
    );

    private volatile long lastSceneVersion = -1L;
    private volatile LayerView lastLayerView;

    public void invalidateAll() {
        meshes.clear();
        dirtyDiffs.clear();
        lastSceneVersion = -1L;
    }

    public void invalidateSection(long sectionKey) {
        dirtyDiffs.add(sectionKey);
        scheduleRebuild(sectionKey);
    }

    public void invalidateDiffAt(BlockPos pos) {
        if (pos == null) return;
        long key = LiveScene.sectionKey(
                SectionPos.blockToSectionCoord(pos.getX()),
                SectionPos.blockToSectionCoord(pos.getY()),
                SectionPos.blockToSectionCoord(pos.getZ())
        );
        if (meshes.containsKey(key)) {
            dirtyDiffs.add(key);
        }
    }

    public void invalidateDiffSection(int sx, int sy, int sz) {
        long key = LiveScene.sectionKey(sx, sy, sz);
        if (meshes.containsKey(key)) {
            dirtyDiffs.add(key);
        }
    }

    /**
     * Synchronizes with {@link LiveScene} and {@link VitruviusLayerState}, scheduling off-thread
     * rebuilds for dirty/new sections and refreshing dirty world-diff overlays on the client thread.
     */
    public void sync(LiveScene scene, VitruviusLayerState layerState, Level level, boolean showDiffs) {
        LayerView layers = layerState.read();
        boolean layersChanged = !layers.equals(lastLayerView);
        long sceneVer = scene.version();
        boolean sceneChanged = sceneVer != lastSceneVersion;

        if (layersChanged || sceneChanged) {
            Set<Long> populated = scene.populatedSections();

            // Prune sections no longer in LiveScene
            meshes.keySet().removeIf(k -> !populated.contains(k));
            dirtyDiffs.removeIf(k -> !populated.contains(k));

            if (layersChanged) {
                lastLayerView = layers;
                lastSceneVersion = sceneVer;
                for (long key : populated) {
                    scheduleRebuild(key);
                    dirtyDiffs.add(key);
                }
            } else {
                lastSceneVersion = sceneVer;
                for (long dirtyKey : scene.dirtySections()) {
                    if (populated.contains(dirtyKey)) {
                        scheduleRebuild(dirtyKey);
                        dirtyDiffs.add(dirtyKey);
                    }
                    scene.clearDirtySection(dirtyKey);
                }
                // Ensure any newly populated sections without a cached mesh are scheduled
                for (long key : populated) {
                    if (!meshes.containsKey(key)) {
                        scheduleRebuild(key);
                        dirtyDiffs.add(key);
                    }
                }
            }
        }

        // Refresh a bounded number of dirty diff overlays per frame on the client thread
        if (showDiffs && level != null && !dirtyDiffs.isEmpty()) {
            int budget = 2;
            for (Long key : dirtyDiffs) {
                if (budget-- <= 0) break;
                dirtyDiffs.remove(key);
                SectionMeshBuilder.SectionMesh current = meshes.get(key);
                if (current == null) continue;
                int sx = SectionPos.x(key);
                int sy = SectionPos.y(key);
                int sz = SectionPos.z(key);
                List<SectionMeshBuilder.DiffBox> diffs = SectionMeshBuilder.buildDiffs(sx, sy, sz, scene, layers, level);
                meshes.put(key, new SectionMeshBuilder.SectionMesh(
                        key, sx, sy, sz,
                        current.solid(), current.cutout(), current.translucent(),
                        diffs
                ));
            }
        }
    }

    private void scheduleRebuild(long key) {
        if (!inFlight.add(key)) return;
        executor.execute(() -> {
            try {
                LiveScene scene = LiveScene.shared();
                LayerView layers = VitruviusLayerState.shared().read();
                int sx = SectionPos.x(key);
                int sy = SectionPos.y(key);
                int sz = SectionPos.z(key);
                SectionMeshBuilder.SectionMesh built = SectionMeshBuilder.buildBlocks(sx, sy, sz, scene, layers);
                SectionMeshBuilder.SectionMesh prev = meshes.get(key);
                List<SectionMeshBuilder.DiffBox> preservedDiffs = prev != null ? prev.diffs() : List.of();
                meshes.put(key, new SectionMeshBuilder.SectionMesh(
                        key, sx, sy, sz,
                        built.solid(), built.cutout(), built.translucent(),
                        preservedDiffs
                ));
                dirtyDiffs.add(key);
            } catch (Throwable t) {
                System.out.println("[Vitruvius] section mesh build failed: " + t);
            } finally {
                inFlight.remove(key);
            }
        });
    }

    public Collection<SectionMeshBuilder.SectionMesh> sections() {
        return meshes.values();
    }
}
