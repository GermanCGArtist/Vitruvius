package dev.vitruvius.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.vitruvius.editor.core.ArrayModifier;
import dev.vitruvius.editor.core.AssemblyBounds;
import dev.vitruvius.editor.core.AssemblyNode;
import dev.vitruvius.editor.core.BakeParts;
import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.EmptyNode;
import dev.vitruvius.editor.core.ExternalNode;
import dev.vitruvius.editor.core.FolderNode;
import dev.vitruvius.editor.core.InstanceNode;
import dev.vitruvius.editor.core.LooseNode;
import dev.vitruvius.editor.core.Mirror;
import dev.vitruvius.editor.core.Modifier;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.ObjectNode;
import dev.vitruvius.editor.core.ProjectNode;
import dev.vitruvius.editor.core.Rot;
import dev.vitruvius.editor.core.Scene;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.scene.BuildFiles;
import dev.vitruvius.schematic.SchematicCache;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Lightweight, metadata-only view of Vitruvius's scene graph for external mods (such as Manhattan's Job Studio).
 *
 * <p>Pure Java (no Minecraft or Litematica imports) so it can be unit-tested headlessly and never loads
 * {@code .litematic} block data during browsing or node resolution.
 */
public final class SceneGraphApi {
    private SceneGraphApi() {}

    /** ImGui drag-and-drop payload type emitted by Vitruvius's Scene window ({@code List<UUID>}). */
    public static final String DRAG_PAYLOAD_TYPE = "LA_NODES";

    /** Known Heavymatica external node type id in Vitruvius. */
    public static final String HEAVYMATICA_TYPE_ID = "heavymatica:heavymatic";
    /** Legacy Heavymatica external node type id from 0.3.0. */
    public static final String HEAVYMATICA_LEGACY_TYPE_ID = "heavymatica:ref";

    /** Resolved placement spec and visibility state for a {@code placementId}-linked Heavymatic node. */
    public record PlacementSpecData(String specJson, boolean enabled, Map<String, Boolean> regionVisible) {}

    private static volatile Function<UUID, PlacementSpecData> heavymaticPlacementResolver = id -> null;

    /** Sets the resolver used for {@code placementId}-linked Heavymatic nodes (registered by PlacementStore). */
    public static void setHeavymaticPlacementResolver(Function<UUID, PlacementSpecData> resolver) {
        heavymaticPlacementResolver = resolver == null ? id -> null : resolver;
    }

    /**
     * One lightweight row of the scene graph tree. Produced without any disk I/O or schematic loading.
     *
     * @param kind one of {@code PROJECT}, {@code LOOSE}, {@code FOLDER}, {@code ASSEMBLY}, {@code OBJECT},
     *             {@code EXTERNAL}, {@code INSTANCE}, {@code EMPTY}
     */
    public record SceneNodeSummary(
            UUID id,
            UUID parentId,
            String name,
            String kind,
            String externalTypeId,
            boolean hidden,
            boolean hasArray,
            int childCount
    ) {}

    /**
     * One lazily resolved schematic placement (including array copies and linked/nested assembly parts).
     * Carries only the filesystem path and world transform — never full schematic block bytes.
     *
     * <p>{@code filePath} placed at the origin (mirror, then turn, about the file's own (0,0,0), as Litematica does)
     * gives the blocks the editor shows. {@code sourceNodeId} is always a node of the scene: a part of a linked
     * assembly or of a folder instance is reported under that assembly or instance.
     *
     * @param trimmedDerived the file was written for this copy (cut by a Boolean or an overlap, in memory only, or not a {@code .litematic})
     * @param rotation Minecraft {@code Rotation} name: {@code NONE}, {@code CLOCKWISE_90}, {@code CLOCKWISE_180}, {@code COUNTERCLOCKWISE_90}
     * @param mirror   Minecraft {@code Mirror} name: {@code NONE}, {@code LEFT_RIGHT}, {@code FRONT_BACK}
     * @param worldBounds inclusive {@code [minX, minY, minZ, maxX, maxY, maxZ]}, or {@code null} if size is unknown
     */
    public record ResolvedSchematic(
            UUID sourceNodeId,
            String name,
            String cell,
            String filePath,
            int originX,
            int originY,
            int originZ,
            String rotation,
            String mirror,
            int[] worldBounds,
            boolean enabled,
            boolean trimmedDerived,
            String fingerprint
    ) {}

    /**
     * One lazily resolved Heavymatic region with world-transformed inclusive boxes ({@code [minX, minY, minZ, maxX, maxY, maxZ]}).
     */
    public record ResolvedHeavymatic(
            UUID sourceNodeId,
            String name,
            String cell,
            String regionName,
            String role,
            List<int[]> worldBoxes,
            boolean hidden,
            String fingerprint
    ) {}

    /** Combined result of resolving a collection of scene node UUIDs. */
    public record ResolvedBundle(
            List<ResolvedSchematic> schematics,
            List<ResolvedHeavymatic> heavymatics,
            List<String> warnings
    ) {}

    // ------------------------------------------------------------------ tree enumeration

    /** Depth-first flat list of lightweight node summaries for the entire scene. Zero disk I/O. */
    public static List<SceneNodeSummary> listTree(Scene scene) {
        List<SceneNodeSummary> out = new ArrayList<>();
        if (scene == null) return out;
        for (Node root : scene.roots()) {
            appendTree(root, null, out);
        }
        return List.copyOf(out);
    }

    private static void appendTree(Node n, UUID parentId, List<SceneNodeSummary> out) {
        String kind = kindOf(n);
        String extType = (n instanceof ExternalNode ext) ? ext.typeId() : "";
        boolean hasArray = hasEnabledArray(n);
        List<Node> kids = n.children();
        out.add(new SceneNodeSummary(n.id(), parentId, n.name(), kind, extType, n.hidden(), hasArray, kids.size()));
        for (Node c : kids) {
            appendTree(c, n.id(), out);
        }
    }

    public static String kindOf(Node n) {
        if (n instanceof ProjectNode) return "PROJECT";
        if (n instanceof LooseNode) return "LOOSE";
        if (n instanceof FolderNode) return "FOLDER";
        if (n instanceof AssemblyNode) return "ASSEMBLY";
        if (n instanceof ObjectNode) return "OBJECT";
        if (n instanceof ExternalNode) return "EXTERNAL";
        if (n instanceof InstanceNode) return "INSTANCE";
        if (n instanceof EmptyNode) return "EMPTY";
        return "NODE";
    }

    private static boolean hasEnabledArray(Node n) {
        List<Modifier> mods = null;
        if (n instanceof ObjectNode o) mods = o.mods();
        else if (n instanceof AssemblyNode a) mods = a.mods();
        else if (n instanceof ExternalNode e) mods = e.mods();
        if (mods == null) return false;
        for (Modifier m : mods) {
            if (m instanceof ArrayModifier arr && arr.enabled()) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ lazy node resolution

    /**
     * Resolves only the requested {@code nodeIds} (and their descendants) into lightweight schematic descriptors
     * and world-transformed Heavymatic regions, without reading any {@code .litematic} block data.
     */
    public static ResolvedBundle resolve(
            Scene scene,
            AssemblyBounds.Env env,
            BiFunction<ObjectNode, Path, Path> fileResolver,
            Function<BakeParts.Part, BuildFiles.Ref> placedFileResolver,
            Collection<UUID> nodeIds
    ) {
        List<ResolvedSchematic> schematics = new ArrayList<>();
        List<ResolvedHeavymatic> heavymatics = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        if (scene == null || nodeIds == null || nodeIds.isEmpty()) {
            return new ResolvedBundle(List.of(), List.of(), List.of());
        }

        // Collect unique existing nodes, keeping only top-most selected ancestors to avoid duplicating children.
        List<Node> selected = new ArrayList<>();
        Set<UUID> selectedSet = new LinkedHashSet<>();
        for (UUID id : nodeIds) {
            if (id == null || !selectedSet.add(id)) continue;
            Node n = scene.byId(id);
            if (n != null) selected.add(n);
        }
        List<Node> topMost = new ArrayList<>();
        for (Node n : selected) {
            boolean covered = false;
            for (Node p = n.parent(); p != null; p = p.parent()) {
                if (selectedSet.contains(p.id())) {
                    covered = true;
                    break;
                }
            }
            if (!covered) topMost.add(n);
        }

        // 1. Expand schematics (ObjectNode, AssemblyNode, FolderNode, ProjectNode, LooseNode, InstanceNode, EmptyNode)
        Set<String> seenSchem = new LinkedHashSet<>();
        for (Node root : topMost) {
            if (hiddenAbove(root)) {
                warnings.add("'" + root.name() + "' is inside a hidden folder or assembly and was left out.");
                continue;
            }
            List<Node> walkTargets = (root instanceof ProjectNode || root instanceof LooseNode)
                    ? root.children()
                    : List.of(root);
            Transform parentWorld = (root instanceof ProjectNode || root instanceof LooseNode)
                    ? Transform.IDENTITY
                    : (root.parent() == null ? Transform.IDENTITY : scene.worldTransform(root.parent()));
            // A node inside an arrayed assembly stands once per copy of that assembly: collect from the assembly, keep the node.
            AssemblyNode arrayed = outermostArrayedAssembly(root);
            if (arrayed != null) {
                walkTargets = List.of(arrayed);
                parentWorld = arrayed.parent() == null ? Transform.IDENTITY : scene.worldTransform(arrayed.parent());
            }
            List<BakeParts.Part> parts = BakeParts.collect(walkTargets, parentWorld, null, env);
            for (BakeParts.Part part : parts) {
                ObjectNode obj = part.object();
                Node source = part.holder() != null ? part.holder() : obj;
                if (arrayed != null && !isUnder(source, root)) continue;
                String label = part.cell().isEmpty() ? source.name() : source.name() + " #" + part.cell();
                BuildFiles.Ref placed = placedFileResolver != null ? placedFileResolver.apply(part) : null;
                if (placed == null) {
                    Path plain = fileResolver != null ? fileResolver.apply(obj, part.base()) : null;
                    if (plain != null) {
                        placed = new BuildFiles.Ref(plain,
                                BuildFiles.fileOrigin(part.world(), SchematicCache.shared().getOrNull(plain)), false);
                    }
                }
                if (placed == null) {
                    warnings.add("Schematic '" + label + "' has no resolvable file path.");
                    continue;
                }
                Path file = placed.file();
                String fileStr = file.toAbsolutePath().normalize().toString();
                Transform w = part.world();
                String dedupKey = obj.id() + "|" + part.cell() + "|" + w.pos().x() + "," + w.pos().y() + "," + w.pos().z()
                        + "|" + w.rot().name() + "|" + w.mirror().name();
                if (!seenSchem.add(dedupKey)) continue;

                int[] bounds = null;
                if (env != null) {
                    Vec3i size = env.size(obj, part.base());
                    if (size != null && size.x() > 0 && size.y() > 0 && size.z() > 0) {
                        Box wb = Box.ofSize(size).transformed(w);
                        bounds = new int[]{
                                wb.min().x(), wb.min().y(), wb.min().z(),
                                wb.maxExclusive().x() - 1, wb.maxExclusive().y() - 1, wb.maxExclusive().z() - 1
                        };
                    }
                }
                String fp = fingerprint(scene, env, source.id());
                schematics.add(new ResolvedSchematic(
                        source.id(),
                        label,
                        part.cell(),
                        fileStr,
                        placed.origin().x(),
                        placed.origin().y(),
                        placed.origin().z(),
                        toMcRotation(w.rot()),
                        toMcMirror(w.mirror()),
                        bounds,
                        !obj.hidden(),
                        placed.derived(),
                        fp
                ));
            }
        }

        // 2. Expand Heavymatica ExternalNodes under the requested roots
        List<SceneObjectView> views = new ArrayList<>();
        for (String type : List.of(HEAVYMATICA_TYPE_ID, HEAVYMATICA_LEGACY_TYPE_ID)) {
            for (ObjectTypes.Placed p : ObjectTypes.placedIn(scene, type, env)) {
                Node own = scene.byId(p.id());
                Node source = own != null ? own : p.ownerId() == null ? null : scene.byId(p.ownerId());
                if (source == null || selected.stream().noneMatch(s -> isUnder(source, s))) continue;
                views.add(new SceneObjectView(source.id(), p.name(), p.cell(), p.world(), p.data(), p.hidden()));
            }
        }
        for (SceneObjectView view : views) {
            if (view == null || view.hidden()) continue;
            parseHeavymaticView(scene, env, view, heavymatics, warnings);
        }

        return new ResolvedBundle(List.copyOf(schematics), List.copyOf(heavymatics), List.copyOf(warnings));
    }

    private static void parseHeavymaticView(
            Scene scene,
            AssemblyBounds.Env env,
            SceneObjectView view,
            List<ResolvedHeavymatic> out,
            List<String> warnings
    ) {
        JsonObject data = view.data();
        String specRaw = null;
        Map<String, Boolean> regionVisible = null;
        if (data != null && data.has("spec") && data.get("spec").isJsonPrimitive()) {
            specRaw = data.get("spec").getAsString();
        } else if (data != null && data.has("placementId") && data.get("placementId").isJsonPrimitive()) {
            String pidStr = data.get("placementId").getAsString();
            if (pidStr == null || pidStr.isBlank()) return;
            UUID pid;
            try {
                pid = UUID.fromString(pidStr);
            } catch (IllegalArgumentException e) {
                return;
            }
            PlacementSpecData resolved = heavymaticPlacementResolver.apply(pid);
            if (resolved == null || !resolved.enabled()) return;
            specRaw = resolved.specJson();
            regionVisible = resolved.regionVisible();
        } else {
            warnings.add("Heavymatic '" + view.name() + "' has no embedded spec.");
            return;
        }
        if (specRaw == null || specRaw.isBlank()) {
            warnings.add("Heavymatic '" + view.name() + "' has an empty spec.");
            return;
        }
        JsonObject root;
        try {
            JsonElement parsed = JsonParser.parseString(specRaw);
            if (!parsed.isJsonObject()) {
                warnings.add("Heavymatic '" + view.name() + "' has invalid spec JSON.");
                return;
            }
            root = parsed.getAsJsonObject();
        } catch (Exception e) {
            warnings.add("Heavymatic '" + view.name() + "' spec parse error: " + e.getMessage());
            return;
        }
        JsonElement regionsEl = root.get("regions");
        if (regionsEl == null || !regionsEl.isJsonArray()) return;

        String fp = fingerprint(scene, env, view.id());
        Transform world = view.world() != null ? view.world() : Transform.IDENTITY;
        for (JsonElement el : regionsEl.getAsJsonArray()) {
            if (!el.isJsonObject()) continue;
            JsonObject reg = el.getAsJsonObject();
            String regionName = reg.has("name") && reg.get("name").isJsonPrimitive()
                    ? reg.get("name").getAsString()
                    : view.name();
            if (regionVisible != null && Boolean.FALSE.equals(regionVisible.get(regionName))) continue;
            String role = reg.has("role") && reg.get("role").isJsonPrimitive()
                    ? reg.get("role").getAsString()
                    : "DIG";
            List<int[]> boxes = new ArrayList<>();
            if (reg.has("boxes") && reg.get("boxes").isJsonArray()) {
                JsonArray arr = reg.getAsJsonArray("boxes");
                for (JsonElement be : arr) {
                    if (!be.isJsonArray()) continue;
                    JsonArray ba = be.getAsJsonArray();
                    if (ba.size() < 6) continue;
                    int x1 = ba.get(0).getAsInt();
                    int y1 = ba.get(1).getAsInt();
                    int z1 = ba.get(2).getAsInt();
                    int x2 = ba.get(3).getAsInt();
                    int y2 = ba.get(4).getAsInt();
                    int z2 = ba.get(5).getAsInt();
                    int minX = Math.min(x1, x2), maxX = Math.max(x1, x2);
                    int minY = Math.min(y1, y2), maxY = Math.max(y1, y2);
                    int minZ = Math.min(z1, z2), maxZ = Math.max(z1, z2);
                    Box local = new Box(new Vec3i(minX, minY, minZ), new Vec3i(maxX + 1, maxY + 1, maxZ + 1));
                    Box transformed = local.transformed(world);
                    boxes.add(new int[]{
                            transformed.min().x(),
                            transformed.min().y(),
                            transformed.min().z(),
                            transformed.maxExclusive().x() - 1,
                            transformed.maxExclusive().y() - 1,
                            transformed.maxExclusive().z() - 1
                    });
                }
            }
            if (!boxes.isEmpty()) {
                out.add(new ResolvedHeavymatic(
                        view.id(),
                        view.name(),
                        view.cell() == null ? "" : view.cell(),
                        regionName,
                        role,
                        List.copyOf(boxes),
                        view.hidden(),
                        fp
                ));
            }
        }
    }

    // ------------------------------------------------------------------ fingerprinting

    /**
     * Fast, metadata-only fingerprint of a node (transform, modifiers, file path / spec JSON, hidden state).
     * Returns {@code null} if the node no longer exists in {@code scene}.
     */
    public static String fingerprint(Scene scene, AssemblyBounds.Env env, UUID nodeId) {
        if (scene == null || nodeId == null) return null;
        Node n = scene.byId(nodeId);
        if (n == null) return null;
        StringBuilder sb = new StringBuilder(128);
        appendFingerprint(scene, env, n, sb, 0);
        // what stands above the node decides whether and how often it is placed
        for (Node p = n.parent(); p != null; p = p.parent()) {
            if (p.hidden()) sb.append("hidden by ").append(p.id()).append(';');
            if (p instanceof AssemblyNode a && AssemblyBounds.hasEnabledArray(a)) {
                sb.append("copies ").append(env == null ? a.mods() : AssemblyBounds.frame(a, null, env).cells()).append(';');
            }
        }
        return shortSha256(sb.toString());
    }

    private static void appendFingerprint(Scene scene, AssemblyBounds.Env env, Node n, StringBuilder sb, int depth) {
        if (depth > AssemblyBounds.MAX_DEPTH) return;
        Transform w = scene.worldTransform(n);
        sb.append(kindOf(n)).append('|')
                .append(n.id()).append('|')
                .append(n.name()).append('|')
                .append(n.hidden()).append('|')
                .append(w.pos().x()).append(',').append(w.pos().y()).append(',').append(w.pos().z()).append('|')
                .append(w.rot().name()).append('|')
                .append(w.mirror().name()).append('|');
        if (n instanceof ObjectNode o) {
            sb.append(o.file()).append('|').append(o.mods()).append(';');
        } else if (n instanceof ExternalNode e) {
            sb.append(e.typeId()).append('|').append(e.data()).append('|').append(e.mods()).append(';');
            appendPlacementSpec(e.data(), sb);
        } else if (n instanceof AssemblyNode a) {
            sb.append(a.source()).append('|').append(a.mods()).append('|').append(a.paramOverrides()).append(';');
            // the parts of a link live in its file, not below the node
            AssemblyBounds.Linked parts = a.isLinked() ? AssemblyBounds.partsOf(a, null, env) : null;
            if (parts != null) for (Node c : parts.parts()) appendFingerprint(scene, env, c, sb, depth + 1);
        } else if (n instanceof InstanceNode in && in.target() != null) {
            for (Node c : in.target().children()) {
                if (!(c instanceof InstanceNode)) appendFingerprint(scene, env, c, sb, depth + 1);
            }
        }
        for (Node c : n.children()) {
            appendFingerprint(scene, env, c, sb, depth);
        }
    }

    /** A Heavymatic that only points to its placement: its regions and visibility are in the placement, not in the node. */
    private static void appendPlacementSpec(JsonObject data, StringBuilder sb) {
        if (data == null || data.has("spec") || !data.has("placementId") || !data.get("placementId").isJsonPrimitive()) return;
        PlacementSpecData p;
        try {
            p = heavymaticPlacementResolver.apply(UUID.fromString(data.get("placementId").getAsString()));
        } catch (IllegalArgumentException e) {
            return;
        }
        if (p == null) return;
        sb.append(p.enabled()).append('|').append(p.specJson()).append('|')
                .append(p.regionVisible() == null ? "" : new java.util.TreeMap<>(p.regionVisible())).append(';');
    }

    private static boolean isUnder(Node n, Node root) {
        for (Node x = n; x != null; x = x.parent()) if (x == root) return true;
        return false;
    }

    private static boolean hiddenAbove(Node n) {
        for (Node p = n.parent(); p != null; p = p.parent()) if (p.hidden()) return true;
        return false;
    }

    /** The outermost assembly above {@code n} whose array places it more than once, or null. */
    private static AssemblyNode outermostArrayedAssembly(Node n) {
        AssemblyNode out = null;
        for (Node p = n.parent(); p != null; p = p.parent()) {
            if (p instanceof AssemblyNode a && AssemblyBounds.hasEnabledArray(a)) out = a;
        }
        return out;
    }

    /**
     * Returns a live, read-only {@link dev.vitruvius.scene.LiveBlockView} over the enclosing world bounds of the
     * given scene nodes, backed by {@link dev.vitruvius.scene.LiveScene}. Evaluates transforms, arrays, Booleans,
     * front-order trims, and HDA assembly parameters in memory.
     */
    public static dev.vitruvius.scene.LiveBlockView queryLiveBlocks(
            Scene scene,
            AssemblyBounds.Env boundsEnv,
            Collection<UUID> nodeIds) {
        return queryLiveBlocks(dev.vitruvius.scene.LiveScene.shared(), scene, boundsEnv, nodeIds);
    }

    public static dev.vitruvius.scene.LiveBlockView queryLiveBlocks(
            dev.vitruvius.scene.LiveScene liveScene,
            Scene scene,
            AssemblyBounds.Env boundsEnv,
            Collection<UUID> nodeIds) {
        if (liveScene == null) return dev.vitruvius.scene.LiveScene.shared().view(new Box(Vec3i.ZERO, Vec3i.ZERO));
        if (scene == null || nodeIds == null || nodeIds.isEmpty()) {
            return liveScene.view(new Box(Vec3i.ZERO, Vec3i.ZERO));
        }
        Box union = new Box(Vec3i.ZERO, Vec3i.ZERO);
        for (UUID id : nodeIds) {
            Node n = scene.byId(id);
            if (n == null) continue;
            Transform parent = n.parent() == null ? Transform.IDENTITY : scene.worldTransform(n.parent());
            for (BakeParts.Part part : BakeParts.collect(List.of(n), parent, null, boundsEnv)) {
                Vec3i sz = boundsEnv == null ? null : boundsEnv.size(part.object(), part.base());
                if (sz != null && sz.x() > 0 && sz.y() > 0 && sz.z() > 0) {
                    union = union.union(Box.ofSize(sz).transformed(part.world()));
                }
            }
        }
        return liveScene.view(union);
    }

    static String toMcRotation(Rot r) {
        if (r == null) return "NONE";
        return switch (r) {
            case NONE -> "NONE";
            case CW_90 -> "CLOCKWISE_90";
            case CW_180 -> "CLOCKWISE_180";
            case CCW_90 -> "COUNTERCLOCKWISE_90";
        };
    }

    static String toMcMirror(Mirror m) {
        if (m == null) return "NONE";
        return switch (m) {
            case NONE -> "NONE";
            case LEFT_RIGHT -> "LEFT_RIGHT";
            case FRONT_BACK -> "FRONT_BACK";
        };
    }

    private static String shortSha256(String text) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(16);
            for (int i = 0; i < 8; i++) out.append(String.format("%02x", d[i]));
            return out.toString();
        } catch (Exception e) {
            return Integer.toHexString(text.hashCode());
        }
    }
}
