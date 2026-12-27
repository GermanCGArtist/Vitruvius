package dev.vitruvius.heavymatica.ui;

import com.google.gson.JsonObject;
import dev.vitruvius.api.SceneObjectView;
import dev.vitruvius.api.VitruviusApi;
import dev.vitruvius.editor.core.Mirror;
import dev.vitruvius.editor.core.Rot;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.heavymatica.Heavymatica;
import dev.vitruvius.heavymatica.core.ArrayConfig;
import dev.vitruvius.heavymatica.core.Box3i;
import dev.vitruvius.heavymatica.core.HeavymaticJson;
import dev.vitruvius.heavymatica.core.HeavymaticRegion;
import dev.vitruvius.heavymatica.core.HeavymaticSpec;
import dev.vitruvius.heavymatica.core.RegionRole;
import dev.vitruvius.heavymatica.core.Rotation;
import dev.vitruvius.heavymatica.place.HeavymaticPlacement;
import dev.vitruvius.heavymatica.place.PlacementStore;
import dev.vitruvius.heavymatica.render.HeavymaticRender;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Keeps one editor object per heavymatic placement, and the two in step. While the editor runs:
 * a placement without an object gets one (under Loose); an object the user moved, turned or hid in the editor moves
 * the placement; a placement changed elsewhere (the configuration window) moves its object; an object made with
 * Add > Heavymatic, or duplicated in the editor, gets a placement of its own; an object whose placement was deleted
 * during this session is removed, while one whose placement this session never had (another world's, or one only the
 * old config/heavymatica file still holds, which is then imported) is kept. A placement remembers its object
 * ({@code editorNode}), so one whose object sits in a closed project gets no Loose stand-in. Whichever side changed
 * since the last pass wins; the editor wins a tie.
 */
public final class ProxySync {
    private ProxySync() {}

    public record WireBox(Box3i box, int argb, boolean fill) {}
    public record CopyBoxes(String key, int rgb, List<Box3i> boxes) {}

    private static final class State {
        UUID nodeId;
        Transform lastNode;        // the object's pose at the end of the last pass
        dev.vitruvius.heavymatica.core.Transform lastPlacement;
        boolean lastHidden;        // the object's (effective) hidden state at the end of the last pass
        boolean lastEnabled;       // the placement's shown state at the end of the last pass
    }

    /** Object data key: the shown state both sides agreed on at the last sync, so a later pass can tell which side changed. */
    static final String SHOWN_KEY = "shown";

    /** What a pass does when the object's and the placement's visibility disagree. */
    enum Visibility { KEEP, NODE_TO_PLACEMENT, PLACEMENT_TO_NODE }

    /**
     * Whichever side changed since the last sync wins; the editor wins a tie and when nothing was recorded yet. A
     * disagreement that neither side made (a hidden folder above the object) is left alone.
     */
    static Visibility settle(boolean nodeShown, boolean placementShown, Boolean lastNodeShown, Boolean lastPlacementShown) {
        if (nodeShown == placementShown) return Visibility.KEEP;
        boolean nodeChanged = lastNodeShown == null || nodeShown != lastNodeShown;
        boolean placementChanged = lastPlacementShown != null && placementShown != lastPlacementShown;
        if (nodeChanged) return Visibility.NODE_TO_PLACEMENT;
        if (placementChanged) return Visibility.PLACEMENT_TO_NODE;
        return Visibility.KEEP;
    }

    private static Boolean shownStamp(SceneObjectView v) {
        try {
            return v.data().has(SHOWN_KEY) ? v.data().get(SHOWN_KEY).getAsBoolean() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Applies {@link #settle} and records the agreed state in the object's data. */
    private static void syncVisibility(HeavymaticPlacement p, SceneObjectView v, Boolean lastNodeShown, Boolean lastPlacementShown) {
        switch (settle(!v.hidden(), p.enabled(), lastNodeShown, lastPlacementShown)) {
            case NODE_TO_PLACEMENT -> p.setEnabled(!v.hidden());
            case PLACEMENT_TO_NODE -> VitruviusApi.setObjectHidden(v.id(), !p.enabled());
            case KEEP -> { }
        }
        Boolean stamp = shownStamp(v);
        if (stamp == null || stamp != p.enabled()) {
            JsonObject data = v.data().deepCopy();
            data.addProperty(SHOWN_KEY, p.enabled());
            VitruviusApi.setObjectData(v.id(), data);
        }
    }

    private static final Map<UUID, State> STATES = new HashMap<>();
    private static boolean failedOnce;
    /** Heavymatics whose object the user deleted: kept so that Undo (the object comes back) can bring them back too. */
    private static final Map<UUID, HeavymaticPlacement> REMOVED = new HashMap<>();
    private static int lastArrayCopyHash;

    static void userDeleted(HeavymaticPlacement p) {
        REMOVED.put(p.id(), p);
        STATES.remove(p.id());
        PlacementStore.remove(p);
    }

    /** Whether the editor shows this placement as an object. */
    public static boolean has(UUID placementId) {
        return STATES.containsKey(placementId);
    }

    public static void tick() {
        if (!PlacementStore.ready()) {
            STATES.clear();
            REMOVED.clear();
            if (lastArrayCopyHash != 0) {
                lastArrayCopyHash = 0;
                HeavymaticRender.markStale();
            }
            return;
        }
        if (!VitruviusApi.editorReady()) return;
        try {
            sync();
            int h = arrayCopyFingerprint();
            if (h != lastArrayCopyHash) {
                lastArrayCopyHash = h;
                HeavymaticRender.markStale();
            }
        } catch (Throwable t) {
            if (!failedOnce) {
                failedOnce = true;
                Heavymatica.LOGGER.warn("Heavymatic editor sync failed", t);
            }
        }
    }

    private static int arrayCopyFingerprint() {
        int h = 1;
        for (CopyBoxes cb : arrayCopyBoxes()) {
            h = 31 * h + cb.key().hashCode();
            h = 31 * h + cb.rgb();
            h = 31 * h + cb.boxes().hashCode();
        }
        return h;
    }

    // ------------------------------------------------------------------ pose maths

    private static Rot rotOf(Rotation r) {
        return Rot.values()[r.ordinal()];
    }

    private static Rotation rotationOf(Rot r) {
        return Rotation.values()[r.ordinal()];
    }

    private static int mirrorCode(dev.vitruvius.heavymatica.core.Mirror m) {
        return m == dev.vitruvius.heavymatica.core.Mirror.LEFT_RIGHT ? 1
                : m == dev.vitruvius.heavymatica.core.Mirror.FRONT_BACK ? 2 : 0;
    }

    private static dev.vitruvius.heavymatica.core.Mirror mirrorOf(Mirror m) {
        return switch (m) {
            case LEFT_RIGHT -> dev.vitruvius.heavymatica.core.Mirror.LEFT_RIGHT;
            case FRONT_BACK -> dev.vitruvius.heavymatica.core.Mirror.FRONT_BACK;
            default -> dev.vitruvius.heavymatica.core.Mirror.NONE;
        };
    }

    private static Mirror vitMirror(dev.vitruvius.heavymatica.core.Mirror m) {
        return switch (m) {
            case LEFT_RIGHT -> Mirror.LEFT_RIGHT;
            case FRONT_BACK -> Mirror.FRONT_BACK;
            default -> Mirror.NONE;
        };
    }

    /** What Heavymatica adds before it turns a mirrored shape (the mirror keeps the box where it was). */
    private static Vec3i mirrorShift(dev.vitruvius.heavymatica.core.Mirror m, Rot rot, HeavymaticPlacement p) {
        Box3i b = p.spec().bounds();
        int sx = b.maxX() + 1, sz = b.maxZ() + 1;
        Vec3i v = m == dev.vitruvius.heavymatica.core.Mirror.FRONT_BACK ? new Vec3i(sx - 1, 0, 0)
                : m == dev.vitruvius.heavymatica.core.Mirror.LEFT_RIGHT ? new Vec3i(0, 0, sz - 1) : Vec3i.ZERO;
        return new Transform(Vec3i.ZERO, rot, Mirror.NONE).applyVector(v);
    }

    /** The object's pose for a placement. */
    static Transform nodePose(HeavymaticPlacement p) {
        dev.vitruvius.heavymatica.core.Transform t = p.transform();
        Rot rot = rotOf(t.rotation());
        Vec3i shift = mirrorShift(t.mirror(), rot, p);
        return new Transform(new Vec3i(t.originX() + shift.x(), t.originY() + shift.y(), t.originZ() + shift.z()), rot, vitMirror(t.mirror()));
    }

    /** The placement's transform for an object's pose (the array stays as it is). */
    static dev.vitruvius.heavymatica.core.Transform placementTransform(HeavymaticPlacement p, Transform node) {
        dev.vitruvius.heavymatica.core.Mirror m = mirrorOf(node.mirror());
        Vec3i shift = mirrorShift(m, node.rot(), p);
        return new dev.vitruvius.heavymatica.core.Transform(node.pos().x() - shift.x(), node.pos().y() - shift.y(), node.pos().z() - shift.z(),
                rotationOf(node.rot()), m, p.transform().array());
    }

    /** Transform for a single Vitruvius array copy (no Heavymatica-side array expansion). */
    public static dev.vitruvius.heavymatica.core.Transform copyTransform(HeavymaticPlacement p, Transform node) {
        dev.vitruvius.heavymatica.core.Mirror m = mirrorOf(node.mirror());
        Vec3i shift = mirrorShift(m, node.rot(), p);
        return new dev.vitruvius.heavymatica.core.Transform(node.pos().x() - shift.x(), node.pos().y() - shift.y(), node.pos().z() - shift.z(),
                rotationOf(node.rot()), m, ArrayConfig.NONE);
    }

    /** World cut boxes for all Vitruvius array copies of heavymatics (excluding base copies already cut via PlacementStore). */
    public static List<Box3i> arrayCutBoxes() {
        List<Box3i> out = new ArrayList<>();
        for (String type : new String[] {HeavymaticObjectType.ID, HeavymaticObjectType.LEGACY_REF}) {
            for (SceneObjectView v : VitruviusApi.objectsOfType(type)) {
                if ("base".equals(v.cell()) || v.hidden()) continue;
                var found = HeavymaticObjectType.placementOf(v.data());
                if (found.isEmpty()) continue;
                HeavymaticPlacement p = found.get();
                if (!p.enabled() || !p.cutaway().cutsTerrain()) continue;
                dev.vitruvius.heavymatica.core.Transform ct = copyTransform(p, v.world());
                for (HeavymaticRegion r : p.spec().regions()) {
                    if (!r.role().cutsTerrain() || !p.isRegionVisible(r.name())) continue;
                    out.addAll(ct.apply(r.boxes()));
                }
            }
        }
        return out;
    }

    /** World wireframe boxes for all non-base Vitruvius array copies of linked heavymatics. */
    public static List<WireBox> arrayCopyWireframes() {
        List<WireBox> out = new ArrayList<>();
        for (String type : new String[] {HeavymaticObjectType.ID, HeavymaticObjectType.LEGACY_REF}) {
            for (SceneObjectView v : VitruviusApi.objectsOfType(type)) {
                if ("base".equals(v.cell()) || v.hidden()) continue;
                var found = HeavymaticObjectType.placementOf(v.data());
                if (found.isEmpty()) continue;
                HeavymaticPlacement p = found.get();
                if (!p.enabled() || !p.cutaway().showsWireframe()) continue;
                dev.vitruvius.heavymatica.core.Transform ct = copyTransform(p, v.world());
                boolean fill = !p.cutaway().cutsTerrain();
                for (HeavymaticRegion r : p.spec().regions()) {
                    if (!p.isRegionVisible(r.name())) continue;
                    int rgb = (r.color() != 0 ? r.color() : r.role().defaultColor()) & 0xFFFFFF;
                    for (Box3i b : ct.apply(r.boxes())) {
                        out.add(new WireBox(b, rgb, fill));
                    }
                }
            }
        }
        return out;
    }

    /** Grouped world boxes of non-base Vitruvius array copies for Distant Horizons LOD sync. */
    public static List<CopyBoxes> arrayCopyBoxes() {
        List<CopyBoxes> out = new ArrayList<>();
        for (String type : new String[] {HeavymaticObjectType.ID, HeavymaticObjectType.LEGACY_REF}) {
            for (SceneObjectView v : VitruviusApi.objectsOfType(type)) {
                if ("base".equals(v.cell()) || v.hidden()) continue;
                var found = HeavymaticObjectType.placementOf(v.data());
                if (found.isEmpty()) continue;
                HeavymaticPlacement p = found.get();
                if (!p.enabled() || !p.cutaway().showsWireframe()) continue;
                dev.vitruvius.heavymatica.core.Transform ct = copyTransform(p, v.world());
                for (HeavymaticRegion r : p.spec().regions()) {
                    if (!p.isRegionVisible(r.name())) continue;
                    int rgb = (r.color() != 0 ? r.color() : r.role().defaultColor()) & 0xFFFFFF;
                    List<Box3i> boxes = ct.apply(r.boxes());
                    if (!boxes.isEmpty()) {
                        out.add(new CopyBoxes(v.id() + ":" + v.cell() + ":" + r.name(), rgb, boxes));
                    }
                }
            }
        }
        return out;
    }

    private static boolean samePose(dev.vitruvius.heavymatica.core.Transform a, dev.vitruvius.heavymatica.core.Transform b) {
        return a.originX() == b.originX() && a.originY() == b.originY() && a.originZ() == b.originZ()
                && a.rotation() == b.rotation() && a.mirror() == b.mirror();
    }

    /** The preset snapshot an older version stored in the object's data ({@code spec}), or null. */
    static HeavymaticSpec snapshotOf(JsonObject data) {
        try {
            if (!data.has("spec")) return null;
            HeavymaticSpec s = HeavymaticJson.read(data.get("spec").getAsString());
            s.bounds();                                                // throws without boxes
            return s;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static JsonObject dataFor(UUID placementId, boolean shown) {
        JsonObject o = new JsonObject();
        o.addProperty(HeavymaticObjectType.KEY, placementId.toString());
        o.addProperty(SHOWN_KEY, shown);
        return o;
    }

    // ------------------------------------------------------------------ the pass

    private static void sync() {
        List<SceneObjectView> views = new ArrayList<>();
        for (String type : new String[] {HeavymaticObjectType.ID, HeavymaticObjectType.LEGACY_REF}) {
            // Linked assembly parts are read-only views. Only real model nodes can store a
            // placement ID. Importing views here creates a new persistent copy every tick.
            for (SceneObjectView v : VitruviusApi.objectsOfType(type)) {
                if ("base".equals(v.cell()) && VitruviusApi.objectExists(v.id())) views.add(v);
            }
        }

        Map<String, SceneObjectView> byPlacement = new HashMap<>();
        Set<UUID> claimed = new HashSet<>();
        List<SceneObjectView> unlinked = new ArrayList<>();
        for (SceneObjectView v : views) {
            String pid = v.data().has(HeavymaticObjectType.KEY) ? v.data().get(HeavymaticObjectType.KEY).getAsString() : "";
            UUID placementId = null;
            try {
                if (!pid.isEmpty()) placementId = UUID.fromString(pid);
            } catch (IllegalArgumentException ignored) {
                // unlinked
            }
            State known = placementId == null ? null : STATES.get(placementId);
            boolean placed = placementId != null && PlacementStore.byId(placementId).isPresent();
            if (placementId == null) {
                unlinked.add(v);
            } else if (!placed && REMOVED.containsKey(placementId)) {
                PlacementStore.add(REMOVED.remove(placementId));    // Undo brought the object back: so the heavymatic returns
                byPlacement.put(placementId.toString(), v);
                claimed.add(placementId);
            } else if (!placed && known != null) {
                VitruviusApi.removeObject(v.id());                  // its heavymatic was deleted elsewhere in this session
                STATES.remove(placementId);
            } else if (!placed && PlacementStore.importLegacy(placementId).isEmpty()) {
                // A placement this session never had: another world's, or one the store lost. Never delete the user's
                // object for that (alpha.79 emptied whole projects this way); it stays as it is.
                continue;
            } else if (known != null && !known.nodeId.equals(v.id()) && VitruviusApi.objectExists(known.nodeId)) {
                unlinked.add(v);                                    // a copy made in the editor: it gets a placement of its own
            } else if (!claimed.add(placementId)) {
                unlinked.add(v);
            } else {
                byPlacement.put(placementId.toString(), v);
            }
        }

        // objects without a placement: Add > Heavymatic (a new 4 x 4 x 4 DIG box) or a copy of an existing one
        for (SceneObjectView v : unlinked) {
            var source = HeavymaticObjectType.placementOf(v.data());
            HeavymaticSpec spec;
            String name;
            HeavymaticSpec snap = source.isPresent() ? null : snapshotOf(v.data());
            if (source.isPresent()) {
                spec = source.get().spec();
                name = source.get().presetName();
            } else if (snap != null) {
                spec = snap;
                String preset = v.data().has("preset") ? v.data().get("preset").getAsString() : "";
                name = preset.isEmpty() ? v.name() : preset;
            } else {
                name = v.name();
                spec = new HeavymaticSpec(name, "", "", List.of(new HeavymaticRegion(name, RegionRole.DIG, RegionRole.DIG.defaultColor(),
                        List.of(Box3i.of(0, 0, 0, 3, 3, 3)))));
            }
            HeavymaticPlacement p = HeavymaticPlacement.create(spec, name, 0, 0, 0);
            p.setTransform(placementTransform(p, v.world()));
            if (source.isPresent()) {
                HeavymaticPlacement src = source.get();
                p.setCutaway(src.cutaway());
                src.regionVisible().forEach(p::setRegionVisible);
                p.setManhattanName(freeManhattanName(src.manhattanName()));
            }
            if (snap != null && v.data().has("cutaway")) {
                try {
                    p.setCutaway(dev.vitruvius.heavymatica.place.CutawayMode.valueOf(v.data().get("cutaway").getAsString()));
                } catch (IllegalArgumentException ignored) {
                    // keeps ON
                }
            }
            if (v.hidden()) p.setEnabled(false);
            p.setEditorNode(v.id());
            PlacementStore.add(p);
            VitruviusApi.setObjectData(v.id(), dataFor(p.id(), p.enabled()));
            State st = new State();
            st.nodeId = v.id();
            st.lastNode = v.world();
            st.lastPlacement = p.transform();
            st.lastHidden = v.hidden();
            st.lastEnabled = p.enabled();
            STATES.put(p.id(), st);
            claimed.add(p.id());
        }

        for (HeavymaticPlacement p : PlacementStore.all()) {
            State st = STATES.get(p.id());
            SceneObjectView v = byPlacement.get(p.id().toString());
            if (v == null && st != null && claimed.contains(p.id())) continue;      // adopted just now
            if (v == null && p.editorNode() != null) {
                // Its object lives in a project that is not open (or was just closed). Adding a Loose stand-in here
                // used to make the real object a "copy" with a second placement when the project opened again.
                continue;
            }
            if (v == null) {
                Transform pose = nodePose(p);
                UUID id = VitruviusApi.addObject(HeavymaticObjectType.ID, p.presetName(), dataFor(p.id(), p.enabled()), pose.pos().x(), pose.pos().y(), pose.pos().z());
                if (id == null) continue;
                VitruviusApi.setObjectPose(id, pose.pos().x(), pose.pos().y(), pose.pos().z(), pose.rot().steps(), mirrorCode(p.transform().mirror()));
                // a placement hidden in the Heavymatica window gets a hidden object, not a visible one that shows nothing
                if (!p.enabled()) VitruviusApi.setObjectHidden(id, true);
                p.setEditorNode(id);
                State ns = new State();
                ns.nodeId = id;
                ns.lastNode = pose;
                ns.lastPlacement = p.transform();
                ns.lastHidden = !p.enabled();
                ns.lastEnabled = p.enabled();
                STATES.put(p.id(), ns);
                continue;
            }
            p.setEditorNode(v.id());
            if (st == null || !st.nodeId.equals(v.id())) {
                // first pass for this object (after joining): the stamp says which side changed while the editor was closed
                Boolean stamp = shownStamp(v);
                syncVisibility(p, v, stamp, stamp);
                st = new State();
                st.nodeId = v.id();
                st.lastNode = v.world();
                st.lastPlacement = p.transform();
                st.lastHidden = v.hidden();
                st.lastEnabled = p.enabled();
                STATES.put(p.id(), st);
                Transform pose = nodePose(p);
                if (!pose.equals(v.world())) pushPose(p, st, pose);
                continue;
            }
            boolean nodeMoved = !v.world().equals(st.lastNode);
            boolean placementMoved = !samePose(p.transform(), st.lastPlacement);
            if (nodeMoved) {
                dev.vitruvius.heavymatica.core.Transform t = placementTransform(p, v.world());
                if (!samePose(t, p.transform())) p.setTransform(t);
                st.lastNode = v.world();
                st.lastPlacement = p.transform();
            } else if (placementMoved) {
                pushPose(p, st, nodePose(p));
            }
            // the editor (H / Alt+H, Properties) and the Heavymatica window both toggle visibility: keep them in step
            syncVisibility(p, v, !st.lastHidden, st.lastEnabled);
            st.lastHidden = v.hidden();
            st.lastEnabled = p.enabled();
        }
        STATES.keySet().removeIf(id -> PlacementStore.byId(id).isEmpty());
    }

    /** {@code base_2}, {@code base_3}, ...: the first Manhattan name no placement uses yet. */
    static String freeManhattanName(String base) {
        Set<String> used = new HashSet<>();
        for (HeavymaticPlacement q : PlacementStore.all()) used.add(q.manhattanName());
        for (int n = 2; ; n++) {
            String name = base + "_" + n;
            if (!used.contains(name)) return name;
        }
    }

    private static void pushPose(HeavymaticPlacement p, State st, Transform pose) {
        if (VitruviusApi.setObjectPose(st.nodeId, pose.pos().x(), pose.pos().y(), pose.pos().z(), pose.rot().steps(), mirrorCode(p.transform().mirror()))) {
            st.lastNode = pose;
            st.lastPlacement = p.transform();
        }
    }

    /** Forget everything (leaving a world). */
    public static void reset() {
        STATES.clear();
        lastArrayCopyHash = 0;
    }
}
