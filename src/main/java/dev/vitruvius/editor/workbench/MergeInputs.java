package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.workbench.AssemblyGraph.Node;
import dev.vitruvius.editor.workbench.AssemblyGraph.Op;
import dev.vitruvius.editor.workbench.GraphEvaluator.Geometry;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Predicate;

import static dev.vitruvius.editor.workbench.AssemblyGraph.MAX_MERGE_INPUTS;

/**
 * Dynamic socket management, migration, reordering, and ordered evaluation for {@link Op#MERGE}.
 * <p>
 * When {@code node.mergeInputs == 0}, the node uses its legacy {@code ("upper", "lower", "mask")} sockets.
 * When {@code node.mergeInputs >= 2}, it exposes {@code in0..in(k-1)} in ascending precedence order plus {@code mask}.
 */
public final class MergeInputs {
    public static final String UPPER = "upper";
    public static final String LOWER = "lower";
    public static final String MASK = "mask";
    public static final String PREFIX = "in";

    private MergeInputs() {}

    public static String key(int index) {
        return PREFIX + index;
    }

    /** Parses a canonical {@code in<k>} key into {@code k}, or {@code -1} if not a canonical variadic key. */
    public static int parseIndex(String key) {
        if (key == null || !key.startsWith(PREFIX) || key.length() <= PREFIX.length()) return -1;
        String tail = key.substring(PREFIX.length());
        if (tail.length() > 1 && tail.charAt(0) == '0') return -1;
        if (tail.length() > 4) return -1;
        for (int i = 0; i < tail.length(); i++) {
            char c = tail.charAt(i);
            if (c < '0' || c > '9') return -1;
        }
        return Integer.parseInt(tail);
    }

    public static boolean isVariadic(Node n) {
        return n != null && n.op == Op.MERGE && n.mergeInputs >= 2;
    }

    public static List<String> sockets(Node n) {
        if (n.mergeInputs <= 0) return Op.MERGE.sockets;
        int count = Math.clamp(n.mergeInputs, 2, MAX_MERGE_INPUTS);
        List<String> keys = new ArrayList<>(count + 1);
        for (int i = 0; i < count; i++) keys.add(key(i));
        keys.add(MASK);
        return List.copyOf(keys);
    }

    /** Resolves {@code in<k>} or {@code Input <k>} (any case) within {@code 0..MAX_MERGE_INPUTS-1}, else null. */
    public static String resolveVariadicKey(String key) {
        if (key == null) return null;
        String trimmed = key.trim().toLowerCase(Locale.ROOT);
        int idx = parseIndex(trimmed);
        if (idx < 0 && trimmed.startsWith("input ")) {
            idx = parseIndex(PREFIX + trimmed.substring(6).trim());
        }
        return idx >= 0 && idx < MAX_MERGE_INPUTS ? key(idx) : null;
    }

    public static boolean canGrow(Node n) {
        return n.op == Op.MERGE && n.mergeInputs < MAX_MERGE_INPUTS;
    }

    /**
     * Side-effect-free lookup for the next geometry slot to wire into {@code n}, returning a free existing socket
     * or the next variadic socket ({@code "in2"} or {@code "in<k>"}) when all current geometry slots are wired.
     * Returns {@code null} only when all {@link AssemblyGraph#MAX_MERGE_INPUTS} slots are already wired.
     */
    public static String nextFreeOrGrowSocket(Node n) {
        if (n.op != Op.MERGE) return null;
        for (String s : sockets(n)) {
            if (!MASK.equals(s) && !n.inputs.containsKey(s)) return s;
        }
        if (n.mergeInputs <= 0) return key(2);
        return n.mergeInputs < MAX_MERGE_INPUTS ? key(n.mergeInputs) : null;
    }

    /**
     * Side-effect-free slot choice for appending a new layer (used by lazy-merge): fills the first unused
     * binary slot if binary, otherwise appends after the highest wired variadic slot (or falls back to an
     * earlier free slot when at the cap).
     */
    public static String appendSlotKey(Node n) {
        if (n.op != Op.MERGE) return null;
        if (n.mergeInputs <= 0) {
            if (!n.inputs.containsKey(LOWER)) return LOWER;
            if (!n.inputs.containsKey(UPPER)) return UPPER;
            return key(2);
        }
        int count = Math.clamp(n.mergeInputs, 2, MAX_MERGE_INPUTS);
        int lastWired = -1;
        for (int i = count - 1; i >= 0; i--) {
            if (n.inputs.containsKey(key(i))) { lastWired = i; break; }
        }
        int next = lastWired + 1;
        if (next < MAX_MERGE_INPUTS) return key(next);
        for (int i = 0; i < MAX_MERGE_INPUTS; i++) {
            if (!n.inputs.containsKey(key(i))) return key(i);
        }
        return null;
    }

    /** Promotes a binary Merge node to variadic ({@code lower->in0}, {@code upper->in1}) and ensures at least {@code minInputs} slots. */
    public static void promote(Node n, int minInputs) {
        if (n.op != Op.MERGE) return;
        int target = Math.clamp(Math.max(2, minInputs), 2, MAX_MERGE_INPUTS);
        if (n.mergeInputs <= 0 || n.inputs.containsKey(LOWER) || n.inputs.containsKey(UPPER)) {
            String lower = n.inputs.remove(LOWER);
            String upper = n.inputs.remove(UPPER);
            String mask = n.inputs.remove(MASK);
            Map<String, String> existing = new LinkedHashMap<>(n.inputs);
            n.inputs.clear();
            if (lower != null && !existing.containsKey(key(0))) n.inputs.put(key(0), lower);
            if (upper != null && !existing.containsKey(key(1))) n.inputs.put(key(1), upper);
            n.inputs.putAll(existing);
            if (mask != null) n.inputs.put(MASK, mask);
        }
        n.mergeInputs = Math.clamp(Math.max(n.mergeInputs, target), 2, MAX_MERGE_INPUTS);
    }

    /** Ensures {@code socket} exists on {@code n}, promoting/growing if {@code socket} is a variadic {@code in<k>} key. */
    public static void prepareSocket(Node n, String socket) {
        if (n == null || n.op != Op.MERGE) return;
        int idx = parseIndex(socket);
        if (idx < 0) return;
        if (idx >= MAX_MERGE_INPUTS) {
            throw new IllegalArgumentException(n.name + " supports at most " + MAX_MERGE_INPUTS
                    + " inputs (in0..in" + (MAX_MERGE_INPUTS - 1) + ")");
        }
        promote(n, idx + 1);
    }

    /** Adds one input slot (promoting binary {@code -> 3} inputs first). */
    public static void addInput(Node n) {
        if (n.op != Op.MERGE) return;
        if (n.mergeInputs <= 0) promote(n, 3);
        else if (n.mergeInputs < MAX_MERGE_INPUTS) n.mergeInputs++;
    }

    /** Removes the highest-index input slot and its wire when {@code mergeInputs > 2}. */
    public static boolean removeLastInput(Node n) {
        if (n.op != Op.MERGE || n.mergeInputs <= 2) return false;
        int last = Math.clamp(n.mergeInputs, 2, MAX_MERGE_INPUTS) - 1;
        n.inputs.remove(key(last));
        n.mergeInputs = last;
        return true;
    }

    /** Shrinks {@code mergeInputs} down to cover the last wired input (minimum 2) when trailing slots are empty. */
    public static boolean trimTrailingUnused(Node n) {
        if (n == null || n.op != Op.MERGE || n.mergeInputs <= 2) return false;
        int count = Math.clamp(n.mergeInputs, 2, MAX_MERGE_INPUTS);
        int lastWired = -1;
        for (int i = count - 1; i >= 0; i--) {
            if (n.inputs.containsKey(key(i))) { lastWired = i; break; }
        }
        int next = Math.max(2, lastWired + 1);
        if (next < count) {
            n.mergeInputs = next;
            return true;
        }
        return false;
    }

    /** Swaps input {@code index} with {@code index + delta} ({@code -1} or {@code +1}) in variadic mode. */
    public static boolean moveInput(Node n, int index, int delta) {
        if (n.op != Op.MERGE || n.mergeInputs < 2) return false;
        int count = Math.clamp(n.mergeInputs, 2, MAX_MERGE_INPUTS);
        int other = index + delta;
        if (index < 0 || index >= count || other < 0 || other >= count) return false;
        String ka = key(index), kb = key(other);
        String va = n.inputs.get(ka), vb = n.inputs.get(kb);
        if (vb == null) n.inputs.remove(ka); else n.inputs.put(ka, vb);
        if (va == null) n.inputs.remove(kb); else n.inputs.put(kb, va);
        return true;
    }

    /** Repairs {@code mergeInputs} and migrates any legacy {@code lower}/{@code upper} wires during validation. */
    public static void repair(Node n) {
        if (n.op != Op.MERGE) { n.mergeInputs = 0; return; }
        if (n.mergeInputs < 0) n.mergeInputs = 0;
        int maxIdx = -1;
        for (String k : n.inputs.keySet()) {
            int idx = parseIndex(k);
            if (idx >= 0 && idx < MAX_MERGE_INPUTS) maxIdx = Math.max(maxIdx, idx);
        }
        if (n.mergeInputs > 0 || maxIdx >= 0) {
            int target = Math.clamp(Math.max(Math.max(2, n.mergeInputs), maxIdx + 1), 2, MAX_MERGE_INPUTS);
            promote(n, target);
            n.mergeInputs = target;
        }
    }

    /** Applies an explicit {@code mergeInputs} edit, migrating wires cleanly between binary and variadic modes. */
    public static void applyExplicitCount(Node n) {
        if (n.op != Op.MERGE) return;
        if (n.mergeInputs <= 0) {
            for (String k : n.inputs.keySet()) {
                int idx = parseIndex(k);
                if (idx >= 2) {
                    throw new IllegalArgumentException(n.name + ": disconnect inputs above in1 before switching back to binary mode");
                }
            }
            n.mergeInputs = 0;
            String in0 = n.inputs.remove(key(0));
            String in1 = n.inputs.remove(key(1));
            if (in0 != null && !n.inputs.containsKey(LOWER)) n.inputs.put(LOWER, in0);
            if (in1 != null && !n.inputs.containsKey(UPPER)) n.inputs.put(UPPER, in1);
        } else {
            promote(n, Math.clamp(n.mergeInputs, 2, MAX_MERGE_INPUTS));
        }
    }

    /** Removes all geometry wires ({@code lower}, {@code upper}, {@code in*}) while leaving {@code mask} intact. */
    public static void clearGeometryWires(Node n) {
        n.inputs.keySet().removeIf(k -> !MASK.equals(k));
    }

    /** Wired variadic geometry sockets of {@code n} in ascending precedence order ({@code in0..in(k-1)}). */
    public static List<String> wiredInputs(Node n) {
        int count = Math.clamp(n.mergeInputs, 2, MAX_MERGE_INPUTS);
        List<String> wired = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String k = key(i);
            if (n.inputs.containsKey(k)) wired.add(k);
        }
        return wired;
    }

    @FunctionalInterface
    public interface LayerOverlay {
        void accept(Geometry layer, Predicate<Vec3i> includes, String sourceName);
    }

    /**
     * Evaluates a variadic {@link Op#MERGE}: overlays wired {@code in0..in(k-1)} in ascending order, applies
     * {@code mask}/{@code invertMask} to the topmost wired layer, and records {@code winners} for overwritten cells.
     */
    public static void mergeVariadic(Node n, AssemblyGraph graph, Geometry result,
                                     Function<String, Geometry> evalGeo,
                                     BiConsumer<Geometry, Predicate<Vec3i>> overlay) {
        mergeVariadic(n, graph, result, evalGeo, (layer, includes, sourceName) -> overlay.accept(layer, includes));
    }

    /**
     * Evaluates a variadic {@link Op#MERGE}: overlays wired {@code in0..in(k-1)} in ascending order, applies
     * {@code mask}/{@code invertMask} to the topmost wired layer, and records {@code winners} and overlap node names
     * for overwritten cells.
     */
    public static void mergeVariadic(Node n, AssemblyGraph graph, Geometry result,
                                     Function<String, Geometry> evalGeo,
                                     LayerOverlay overlay) {
        List<String> wired = wiredInputs(n);
        Geometry mask = n.inputs.containsKey(MASK) ? evalGeo.apply(MASK) : null;
        Predicate<Vec3i> includes = p -> mask == null || mask.blocks.containsKey(p) != n.invertMask;
        if (mask != null) result.notes.addAll(mask.notes, Placement.IDENTITY);
        List<Geometry> priorLayers = new ArrayList<>(wired.size());
        List<String> priorNames = new ArrayList<>(wired.size());
        for (int i = 0; i < wired.size(); i++) {
            String socket = wired.get(i);
            Geometry layer = evalGeo.apply(socket);
            Predicate<Vec3i> layerIncludes = (i == wired.size() - 1) ? includes : p -> true;
            String sourceName = graph.find(n.inputs.get(socket)).name;
            List<Vec3i> overwritten = null;
            Map<Vec3i, String> prevOwners = null;
            if (!result.blocks.isEmpty()) {
                for (Vec3i p : layer.blocks.keySet()) {
                    if (result.blocks.containsKey(p) && layerIncludes.test(p)) {
                        if (overwritten == null) overwritten = new ArrayList<>();
                        overwritten.add(p);
                        if (result.winners.get(p) == null && priorLayers.size() > 1) {
                            for (int j = priorLayers.size() - 1; j >= 0; j--) {
                                if (priorLayers.get(j).blocks.containsKey(p)) {
                                    if (prevOwners == null) prevOwners = new HashMap<>();
                                    prevOwners.put(p, priorNames.get(j));
                                    break;
                                }
                            }
                        }
                    }
                }
            }
            overlay.accept(layer, layerIncludes, sourceName);
            priorLayers.add(layer);
            priorNames.add(sourceName);
            if (overwritten != null) {
                for (Vec3i p : overwritten) {
                    if (!result.blocks.containsKey(p)) continue;
                    if (prevOwners != null && result.overlapNodes.containsKey(p)) {
                        String prevOwner = prevOwners.get(p);
                        if (prevOwner != null) {
                            String incoming = layer.winners.getOrDefault(p, sourceName);
                            result.overlapNodes.put(p, GraphEvaluator.formatOverlapNode(prevOwner, incoming));
                        }
                    }
                    result.winners.put(p, sourceName);
                }
            }
        }
    }
}
