package dev.vitruvius.editor.mc;

import dev.vitruvius.editor.core.Mirror;
import dev.vitruvius.editor.core.Rot;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.scene.LivePlacement;
import dev.vitruvius.scene.LiveScene;
import dev.vitruvius.schematic.Schematic;
import dev.vitruvius.schematic.SchematicCache;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Standalone {@link PlacementPort} backed directly by {@link LiveScene} and {@link SchematicCache}.
 * Replaces {@link LitematicaAdapter} so Vitruvius requires neither Litematica nor derived disk files.
 */
public final class VitruviusPlacementPort implements PlacementPort {
    private static final VitruviusPlacementPort SHARED = new VitruviusPlacementPort();

    public static VitruviusPlacementPort shared() {
        return SHARED;
    }

    private final LiveScene scene;
    private final Map<String, PlacementState> states = new ConcurrentHashMap<>();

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
        Schematic schematic = SchematicCache.shared().getOrNull(file);
        if (schematic == null) return null;
        String id = resolveId(preferredId);
        Transform transform = new Transform(origin, rot, mirror).canonical();
        PlacementState st = new PlacementState(file, transform.pos(), transform.rot(), transform.mirror(), enabled, render, name);
        states.put(id, st);
        scene.putPlacement(new LivePlacement(
                id, name, file, schematic, transform, enabled, render, 0, null, List.of(), Set.of()));
        return id;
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
        if (schematic == null) return null;
        String id = (preferredId != null && !preferredId.isBlank()) ? preferredId : UUID.randomUUID().toString();
        Transform transform = new Transform(origin, rot, mirror).canonical();
        PlacementState st = new PlacementState(null, transform.pos(), transform.rot(), transform.mirror(), enabled, render, name);
        states.put(id, st);
        LivePlacement existing = scene.placement(id);
        if (existing != null
                && existing.schematic() == schematic
                && existing.transform().equals(transform)
                && existing.enabled() == enabled
                && existing.render() == render
                && Objects.equals(existing.name(), name)) {
            return id;
        }
        int front = existing != null ? existing.frontOrder() : 0;
        UUID owner = existing != null ? existing.ownerId() : null;
        List<LivePlacement.BooleanRule> bools = existing != null ? existing.booleans() : List.of();
        Set<String> disabled = existing != null ? existing.disabledRegions() : Set.of();
        scene.putPlacement(new LivePlacement(
                id, name, null, schematic, transform, enabled, render, front, owner, bools, disabled));
        return id;
    }

    @Override
    public void update(String hashId, Vec3i origin, Rot rot, Mirror mirror, boolean enabled, boolean render) {
        if (hashId == null) return;
        PlacementState prev = states.get(hashId);
        LivePlacement lp = scene.placement(hashId);
        if (prev == null || lp == null) return;
        Transform transform = new Transform(origin, rot, mirror).canonical();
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
    public void markRebuild(String hashId) {
        if (hashId == null) return;
        LivePlacement lp = scene.placement(hashId);
        if (lp != null) {
            scene.putPlacement(lp);
        }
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
