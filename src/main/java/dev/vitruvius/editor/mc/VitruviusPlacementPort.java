package dev.vitruvius.editor.mc;

import dev.vitruvius.editor.core.Mirror;
import dev.vitruvius.editor.core.Rot;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.render.SchematicLoadingHud;
import dev.vitruvius.scene.LivePlacement;
import dev.vitruvius.scene.LiveScene;
import dev.vitruvius.schematic.Schematic;
import dev.vitruvius.schematic.SchematicCache;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Standalone {@link PlacementPort} backed directly by {@link LiveScene} and {@link SchematicCache}.
 * Replaces {@link LitematicaAdapter} so Vitruvius requires neither Litematica nor derived disk files.
 */
public final class VitruviusPlacementPort implements PlacementPort {
    @Override public boolean componentLayers(){return true;}
    @Override public void component(String id,boolean visible){scene.component(id,visible);}
    private static final VitruviusPlacementPort SHARED = new VitruviusPlacementPort();

    public static VitruviusPlacementPort shared() {
        return SHARED;
    }

    private static final long SYNC_VOLUME_LIMIT = 65_536L;

    private final LiveScene scene;
    private final Map<String, PlacementState> states = new ConcurrentHashMap<>();
    private final ExecutorService loader = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "vitruvius-schematic-loader");
        t.setDaemon(true);
        return t;
    });

    public VitruviusPlacementPort() {
        this(LiveScene.shared());
    }

    public VitruviusPlacementPort(LiveScene scene) {
        this.scene = Objects.requireNonNull(scene, "scene");
    }

    @Override
    public String create(
            Path file,
            Vec3i origin,
            Rot rot,
            Mirror mirror,
            String name,
            boolean enabled,
            boolean render,
            String preferredId) {
        if (file == null) return null;
        String id = resolveId(preferredId);
        Transform transform = new Transform(origin, rot, mirror).canonical();
        PlacementState st = new PlacementState(file, transform.pos(), transform.rot(), transform.mirror(), enabled, render, name);
        states.put(id, st);

        Schematic cached = SchematicCache.shared().getIfCached(file);
        if (cached != null && cached.totalVolume() <= SYNC_VOLUME_LIMIT) {
            scene.putPlacement(new LivePlacement(
                    id, name, file, cached, transform, enabled, render, 0, null, List.of(), Set.of()));
        } else {
            scheduleLoad(id, st);
        }
        return id;
    }

    private void scheduleLoad(String id, PlacementState initialState) {
        String label = (initialState.name() != null && !initialState.name().isBlank())
                ? initialState.name()
                : (initialState.file() != null ? initialState.file().getFileName().toString() : "schematic");
        SchematicLoadingHud.beginLoad(label);
        loader.execute(() -> {
            try {
                Schematic schematic = SchematicCache.shared().getOrNull(initialState.file());
                PlacementState latest = states.get(id);
                if (latest == null || schematic == null) {
                    if (schematic == null) states.remove(id);
                    return;
                }
                scene.putPlacement(new LivePlacement(
                        id, latest.name(), latest.file(), schematic, latest.transform(),
                        latest.enabled(), latest.render(), 0, null, List.of(), Set.of()));
            } catch (Throwable t) {
                System.out.println("[Vitruvius] async schematic load failed (" + label + "): " + t);
            } finally {
                SchematicLoadingHud.endLoad();
            }
        });
    }

    /**
     * Registers or updates an in-memory schematic (e.g. an HDA procedural assembly evaluated in RAM)
     * without writing any {@code .litematic} file to disk.
     */
    public String putInMemory(
            String preferredId,
            Schematic schematic,
            Vec3i origin,
            Rot rot,
            Mirror mirror,
            String name,
            boolean enabled,
            boolean render) {
        return putInMemory(preferredId, schematic, origin, rot, mirror, name, enabled, render, false, null);
    }

    @Override
    public String putInMemory(
            String preferredId,
            Schematic schematic,
            Vec3i origin,
            Rot rot,
            Mirror mirror,
            String name,
            boolean enabled,
            boolean render,
            boolean draft,
            String fingerprint) {
        if (schematic == null) return null;
        String id = (preferredId != null && !preferredId.isBlank()) ? preferredId : UUID.randomUUID().toString();
        Transform transform = new Transform(origin, rot, mirror).canonical();
        PlacementState st = new PlacementState(null, transform.pos(), transform.rot(), transform.mirror(), enabled, render, name);
        states.put(id, st);
        LivePlacement existing = scene.placement(id);
        boolean sameContent = existing != null && (existing.schematic() == schematic
                || (fingerprint != null && fingerprint.equals(existing.contentFingerprint())));
        if (existing != null
                && sameContent
                && existing.isDraft() == draft
                && existing.transform().equals(transform)
                && existing.enabled() == enabled
                && existing.render() == render
                && Objects.equals(existing.name(), name)) {
            dev.vitruvius.perf.PerfMonitor.get().incCounter(dev.vitruvius.perf.PerfCounter.MESH_SECTIONS_REUSED);
            return id;
        }
        int front = existing != null ? existing.frontOrder() : 0;
        UUID owner = existing != null ? existing.ownerId() : null;
        List<LivePlacement.BooleanRule> bools = existing != null ? existing.booleans() : List.of();
        Set<String> disabled = existing != null ? existing.disabledRegions() : Set.of();
        scene.putPlacement(new LivePlacement(
                id, name, null, schematic, transform, enabled, render, front, owner, bools, disabled, draft, fingerprint));
        return id;
    }

    @Override
    public void update(String hashId, Vec3i origin, Rot rot, Mirror mirror, boolean enabled, boolean render) {
        if (hashId == null) return;
        PlacementState prev = states.get(hashId);
        if (prev == null) return;
        LivePlacement lp = scene.placement(hashId);
        Transform transform = new Transform(origin, rot, mirror).canonical();
        if (lp == null) {
            // the scene lost it (cleared on leaving the world): put it back instead of silently dropping the update
            PlacementState next = new PlacementState(prev.file(), transform.pos(), transform.rot(), transform.mirror(), enabled, render, prev.name());
            if (!restore(hashId, next)) states.remove(hashId);
            return;
        }
        if (lp.transform().equals(transform) && lp.enabled() == enabled && lp.render() == render) {
            return;
        }
        states.put(hashId, new PlacementState(prev.file(), transform.pos(), transform.rot(), transform.mirror(), enabled, render, prev.name()));
        scene.putPlacement(lp.withTransform(transform, enabled, render));
    }

    @Override
    public void remove(String hashId) {
        if (hashId == null) return;
        states.remove(hashId);
        scene.removePlacement(hashId);
    }

    @Override
    public PlacementState read(String hashId) {
        return hashId == null ? null : states.get(hashId);
    }

    @Override
    public Set<String> allHashIds() {
        return Set.copyOf(states.keySet());
    }

    @Override
    public boolean ownsPlacements() {
        return true;
    }

    @Override
    public void markRebuild(String hashId) {
        if (hashId == null) return;
        LivePlacement lp = scene.placement(hashId);
        if (lp != null) {
            scene.putPlacement(lp);
        } else {
            PlacementState st = states.get(hashId);
            if (st != null && !restore(hashId, st)) states.remove(hashId);
        }
    }

    /**
     * Re-entering the same world: {@link LiveScene} was cleared on disconnect while the placements were kept here, so
     * the reconciler saw them as existing and never created them again; the scene stayed empty until each object was
     * hidden and shown. Puts every remembered placement back into the scene; one whose schematic cannot be read any
     * more (or that lived only in memory) is forgotten, so the reconciler creates it afresh.
     */
    public void restoreScene() {
        for (var e : List.copyOf(states.entrySet())) {
            String id = e.getKey();
            if (scene.placement(id) != null) continue;
            if (!restore(id, e.getValue())) states.remove(id);
        }
    }

    /** Entering another world: placements of the previous one are forgotten (the scene no longer has them). */
    public void forgetMissing() {
        states.keySet().removeIf(id -> scene.placement(id) == null);
    }

    private boolean restore(String id, PlacementState st) {
        if (st.file() == null) return false;
        states.put(id, st);
        Schematic cached = SchematicCache.shared().getIfCached(st.file());
        if (cached != null && cached.totalVolume() <= SYNC_VOLUME_LIMIT) {
            scene.putPlacement(new LivePlacement(
                    id, st.name(), st.file(), cached, st.transform(), st.enabled(), st.render(), 0, null, List.of(), Set.of()));
        } else {
            scheduleLoad(id, st);
        }
        return true;
    }

    @Override
    public void copySubRegions(String fromId, String toId) {
        if (fromId == null || toId == null || fromId.equals(toId)) return;
        LivePlacement from = scene.placement(fromId);
        LivePlacement to = scene.placement(toId);
        if (from != null && to != null && !from.disabledRegions().equals(to.disabledRegions())) {
            scene.putPlacement(to.withDisabledRegions(from.disabledRegions()));
        }
    }

    private String resolveId(String preferredId) {
        if (preferredId != null && !preferredId.isBlank() && !states.containsKey(preferredId)) {
            try {
                UUID.fromString(preferredId);
                return preferredId;
            } catch (IllegalArgumentException ignored) {}
        }
        String id;
        do {
            id = UUID.randomUUID().toString();
        } while (states.containsKey(id));
        return id;
    }
}
