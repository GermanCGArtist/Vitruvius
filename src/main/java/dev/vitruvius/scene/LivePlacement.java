package dev.vitruvius.scene;

import dev.vitruvius.editor.core.*;
import dev.vitruvius.editor.mc.TransformMath;
import dev.vitruvius.schematic.BlockPaletteGrid;
import dev.vitruvius.schematic.Schematic;

import java.nio.file.Path;
import java.util.*;

/**
 * One active schematic placement in {@link LiveScene}, holding its immutable {@link Schematic},
 * world {@link Transform}, visibility, front-order priority, and Boolean modifier rules.
 */
public final class LivePlacement {
    public record BooleanRule(BooleanModifier.Op op, List<String> targetPlacementIds) {
        public BooleanRule {
            targetPlacementIds = targetPlacementIds == null ? List.of() : List.copyOf(targetPlacementIds);
        }
    }

    private final String id;
    private final String name;
    private final Path sourceFile;
    private final Schematic schematic;
    private final Transform transform;
    private final Transform inverseTransform;
    private final Box worldBox;
    private final boolean enabled;
    private final boolean render;
    private final int frontOrder;
    private final UUID ownerId;
    private final List<BooleanRule> booleans;
    private final Set<String> disabledRegions;
    private final boolean draft;
    private final String contentFingerprint;

    public LivePlacement(
            String id,
            String name,
            Path sourceFile,
            Schematic schematic,
            Transform transform,
            boolean enabled,
            boolean render,
            int frontOrder,
            UUID ownerId,
            List<BooleanRule> booleans,
            Set<String> disabledRegions) {
        this(id, name, sourceFile, schematic, transform, enabled, render, frontOrder, ownerId, booleans, disabledRegions, false, null);
    }

    public LivePlacement(
            String id,
            String name,
            Path sourceFile,
            Schematic schematic,
            Transform transform,
            boolean enabled,
            boolean render,
            int frontOrder,
            UUID ownerId,
            List<BooleanRule> booleans,
            Set<String> disabledRegions,
            boolean draft,
            String contentFingerprint) {
        this.id = Objects.requireNonNull(id, "id");
        this.name = name == null ? id : name;
        this.sourceFile = sourceFile;
        this.schematic = Objects.requireNonNull(schematic, "schematic");
        this.transform = (transform == null ? Transform.IDENTITY : transform).canonical();
        this.inverseTransform = TransformMath.inverse(this.transform);
        this.enabled = enabled;
        this.render = render;
        this.frontOrder = frontOrder;
        this.ownerId = ownerId != null ? ownerId : deterministicUuid(this.id);
        this.booleans = booleans == null ? List.of() : List.copyOf(booleans);
        this.disabledRegions = disabledRegions == null ? Set.of() : Set.copyOf(disabledRegions);
        this.draft = draft;
        this.contentFingerprint = contentFingerprint;

        if (schematic.sizeX() > 0 && schematic.sizeY() > 0 && schematic.sizeZ() > 0) {
            this.worldBox = Box.ofSize(new Vec3i(schematic.sizeX(), schematic.sizeY(), schematic.sizeZ()))
                    .transformed(this.transform);
        } else {
            this.worldBox = new Box(this.transform.pos(), this.transform.pos());
        }
    }

    public String id() { return id; }
    public String name() { return name; }
    public Path sourceFile() { return sourceFile; }
    public Schematic schematic() { return schematic; }
    public Transform transform() { return transform; }
    public Box worldBox() { return worldBox; }
    public boolean enabled() { return enabled; }
    public boolean render() { return render; }
    public boolean isActive() { return enabled && render && worldBox.volume() > 0; }
    public int frontOrder() { return frontOrder; }
    public UUID ownerId() { return ownerId; }
    public List<BooleanRule> booleans() { return booleans; }
    public Set<String> disabledRegions() { return disabledRegions; }
    public boolean isDraft() { return draft; }
    public String contentFingerprint() { return contentFingerprint; }

    public LivePlacement withTransform(Transform newTransform, boolean newEnabled, boolean newRender) {
        return new LivePlacement(id, name, sourceFile, schematic, newTransform, newEnabled, newRender,
                frontOrder, ownerId, booleans, disabledRegions, draft, contentFingerprint);
    }

    public LivePlacement withDisabledRegions(Set<String> newDisabledRegions) {
        return new LivePlacement(id, name, sourceFile, schematic, transform, enabled, render,
                frontOrder, ownerId, booleans, newDisabledRegions, draft, contentFingerprint);
    }

    public LivePlacement withRules(int newFrontOrder, UUID newOwnerId, List<BooleanRule> newBooleans) {
        return new LivePlacement(id, name, sourceFile, schematic, transform, enabled, render,
                newFrontOrder, newOwnerId, newBooleans, disabledRegions, draft, contentFingerprint);
    }

    public LivePlacement withPreviewMeta(boolean newDraft, String newContentFingerprint) {
        return new LivePlacement(id, name, sourceFile, schematic, transform, enabled, render,
                frontOrder, ownerId, booleans, disabledRegions, newDraft, newContentFingerprint);
    }

    /**
     * Whether this placement has a block at a world position, as a cutting shape: unlike {@link #rawBlockAt} also while
     * its own blocks are not drawn (a cutter shown as wire), and without working out the turned block state.
     */
    public boolean solidAt(int wx, int wy, int wz) {
        if (!enabled) return false;
        Vec3i lo = worldBox.min(), hi = worldBox.maxExclusive();
        if (wx < lo.x() || wy < lo.y() || wz < lo.z() || wx >= hi.x() || wy >= hi.y() || wz >= hi.z()) return false;
        Vec3i local = inverseTransform.apply(new Vec3i(wx, wy, wz));
        for (var region : schematic.regions().values()) {
            if (disabledRegions.contains(region.name())) continue;
            int rx = local.x() - region.posX(), ry = local.y() - region.posY(), rz = local.z() - region.posZ();
            if (region.blocks().inBounds(rx, ry, rz) && !BlockPaletteGrid.isAir(region.blocks().get(rx, ry, rz))) return true;
        }
        return false;
    }

    public String rawBlockAt(int wx, int wy, int wz) {
        if (!isActive()) return BlockPaletteGrid.AIR;
        if (!worldBox.contains(new Vec3i(wx, wy, wz))) return BlockPaletteGrid.AIR;
        Vec3i local = inverseTransform.apply(new Vec3i(wx, wy, wz));
        int lx = local.x(), ly = local.y(), lz = local.z();
        if (lx < 0 || ly < 0 || lz < 0 || lx >= schematic.sizeX() || ly >= schematic.sizeY() || lz >= schematic.sizeZ()) {
            return BlockPaletteGrid.AIR;
        }
        String raw = BlockPaletteGrid.AIR;
        for (var region : schematic.regions().values()) {
            if (disabledRegions.contains(region.name())) continue;
            int rx = lx - region.posX();
            int ry = ly - region.posY();
            int rz = lz - region.posZ();
            if (region.blocks().inBounds(rx, ry, rz)) {
                String s = region.blocks().get(rx, ry, rz);
                if (!BlockPaletteGrid.isAir(s)) {
                    raw = s;
                    break;
                }
            }
        }
        if (BlockPaletteGrid.isAir(raw)) return BlockPaletteGrid.AIR;
        return BlockStateTransform.transform(raw, transform.rot(), transform.mirror());
    }

    private static UUID deterministicUuid(String id) {
        try {
            return UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            return UUID.nameUUIDFromBytes(id.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
    }
}
