package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.workbench.AssemblyGraph.*;
import dev.vitruvius.editor.workbench.GraphEvaluator.*;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * Pivot-aware coordinate transforms, mirrors, and radial/mirror symmetry arrays in unified block-index space.
 */
final class SymmetryOps {
    @FunctionalInterface
    interface OverlayFn {
        void apply(Geometry dest, Geometry source, UnaryOperator<Vec3i> move, UnaryOperator<String> stateTransform,
                   Predicate<Vec3i> includes, boolean copyRegions, String sourceName);
    }

    private SymmetryOps() {}

    static boolean usesPivot(Node n) {
        return n.op == Op.SYMMETRY_ARRAY
                || n.usePivot
                || n.pivotCenter
                || n.inputs.containsKey("pivot")
                || n.refs.containsKey("pivot");
    }

    static Vec3d resolvePivot(Node n, Geometry source, Supplier<Vec3d> pivotInput) {
        if (!usesPivot(n)) return Vec3d.ZERO;
        if (n.pivotCenter) return SymmetryCheck.boundsCenter(source);
        return pivotInput.get();
    }

    static UnaryOperator<Vec3i> rotationMove(GridRotation rotation, Vec3d pivot, Vec3i offset) {
        if (rotation.equals(GridRotation.NONE)) {
            return offset.equals(Vec3i.ZERO) ? UnaryOperator.identity() : p -> p.add(offset);
        }
        if (pivot == null || pivot.equals(Vec3d.ZERO)) {
            return offset.equals(Vec3i.ZERO) ? rotation::apply : p -> rotation.apply(p).add(offset);
        }
        return p -> rotation.apply(Vec3d.of(p).sub(pivot)).add(pivot).toVec3i().add(offset);
    }

    static Geometry mirror(Node n, Geometry source, Vec3d pivot, Sources sources, OverlayFn overlay, String sourceName) {
        int axis = Math.clamp(n.axis, 0, 2);
        Geometry out = new Geometry();
        boolean pivotMode = usesPivot(n);
        if (source.blocks.isEmpty() && source.cuts.isEmpty() && (!pivotMode || source.regions.isEmpty())) {
            return out;
        }

        UnaryOperator<Vec3i> flip;
        if (pivotMode) {
            long twice = Math.round(2.0 * pivot.get(axis));
            flip = p -> p.with(axis, (int) (twice - p.get(axis)));
        } else {
            int max = Integer.MIN_VALUE;
            for (Vec3i p : source.blocks.keySet()) max = Math.max(max, p.get(axis));
            if (max == Integer.MIN_VALUE) for (Vec3i p : source.cuts) max = Math.max(max, p.get(axis));
            // A block [c, c+1] mirrored across plane q lands on [2q-c-1, 2q-c]: twice the plane is all we need.
            long twice = n.atEdge ? (n.shareMiddle ? 2L * max + 1 : 2L * max + 2) : Math.round(2 * n.value);
            flip = p -> p.with(axis, (int) (twice - 1 - p.get(axis)));
        }

        overlay.apply(out, source, flip, sources.blockMirror(axis), p -> true, true, sourceName);
        return out;
    }

    static void symmetryArray(Node n, Geometry source, Vec3d pivot, Geometry dest, Sources sources,
                              OverlayFn overlay, String sourceName) {
        SymmetryMode mode = n.symmetryMode == null ? SymmetryMode.ROTATE_4 : n.symmetryMode;
        switch (mode) {
            case ROTATE_4 -> {
                for (int turns = 0; turns < 4; turns++) {
                    GridRotation rot = new GridRotation(0, turns, 0);
                    UnaryOperator<Vec3i> move = rotationMove(rot, pivot, Vec3i.ZERO);
                    UnaryOperator<String> state = rot.equals(GridRotation.NONE) ? null : sources.blockRotation(rot);
                    overlay.apply(dest, source, move, state, p -> true, true, sourceName);
                }
            }
            case ROTATE_2 -> {
                for (int turns : new int[]{0, 2}) {
                    GridRotation rot = new GridRotation(0, turns, 0);
                    UnaryOperator<Vec3i> move = rotationMove(rot, pivot, Vec3i.ZERO);
                    UnaryOperator<String> state = rot.equals(GridRotation.NONE) ? null : sources.blockRotation(rot);
                    overlay.apply(dest, source, move, state, p -> true, true, sourceName);
                }
            }
            case MIRROR_X -> {
                overlay.apply(dest, source, UnaryOperator.identity(), null, p -> true, true, sourceName);
                long tx = Math.round(2.0 * pivot.x());
                UnaryOperator<Vec3i> mx = p -> p.with(0, (int) (tx - p.x()));
                overlay.apply(dest, source, mx, sources.blockMirror(0), p -> true, true, sourceName);
            }
            case MIRROR_Z -> {
                overlay.apply(dest, source, UnaryOperator.identity(), null, p -> true, true, sourceName);
                long tz = Math.round(2.0 * pivot.z());
                UnaryOperator<Vec3i> mz = p -> p.with(2, (int) (tz - p.z()));
                overlay.apply(dest, source, mz, sources.blockMirror(2), p -> true, true, sourceName);
            }
            case MIRROR_XZ -> {
                overlay.apply(dest, source, UnaryOperator.identity(), null, p -> true, true, sourceName);
                long tx = Math.round(2.0 * pivot.x());
                long tz = Math.round(2.0 * pivot.z());
                UnaryOperator<Vec3i> mx = p -> p.with(0, (int) (tx - p.x()));
                UnaryOperator<Vec3i> mz = p -> p.with(2, (int) (tz - p.z()));
                UnaryOperator<Vec3i> mxz = p -> new Vec3i((int) (tx - p.x()), p.y(), (int) (tz - p.z()));
                UnaryOperator<String> mirrorX = sources.blockMirror(0);
                UnaryOperator<String> mirrorZ = sources.blockMirror(2);
                overlay.apply(dest, source, mx, mirrorX, p -> true, true, sourceName);
                overlay.apply(dest, source, mz, mirrorZ, p -> true, true, sourceName);
                overlay.apply(dest, source, mxz, s -> mirrorZ.apply(mirrorX.apply(s)), p -> true, true, sourceName);
            }
        }
    }
}
