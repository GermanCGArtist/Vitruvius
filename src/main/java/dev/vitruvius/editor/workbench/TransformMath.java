package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;

/**
 * The whole-block maths behind the Transform node's viewport handle (no ImGui, so it is unit-tested).
 *
 * <p>A Transform maps each input block {@code x} to {@code R(S(x - pivot)) + pivot + offset}: scale {@code S} and
 * rotation {@code R} both happen about the pivot block, then the offset moves the result, Houdini's xform order. The
 * handle sits on the centre of the block {@code pivot + offset}, the block the pivot block lands on.
 */
final class TransformMath {
    private TransformMath() {}

    record Xform(Vec3i offset, GridRotation rotation, Vec3i scale, Vec3i pivot) {
        /** The block the handle sits on. */
        Vec3i handle() { return pivot.add(offset); }
    }

    /**
     * Moves the pivot by {@code d} without moving the result: the offset makes up for it. Moving the pivot block by
     * {@code d} shifts every scaled block by {@code -s*d} before the turn, so the offset gains {@code R(s*d) - d}.
     */
    static Xform movePivot(Xform t, Vec3i d) {
        Vec3i sd = new Vec3i(t.scale.x()*d.x(), t.scale.y()*d.y(), t.scale.z()*d.z());
        return new Xform(t.offset.sub(d).add(t.rotation.apply(sd)), t.rotation, t.scale, t.pivot.add(d));
    }

    /**
     * Puts the handle as near the block {@code target} as the scale allows (exactly there at scale 1), the result
     * unchanged: Houdini's "centre pivot" once {@code target} is the middle of the output.
     */
    static Xform pivotAt(Xform t, Vec3i target) {
        // the handle moves by R(s*d), so d = (R^-1 (target - handle)) / s, rounded to whole blocks
        Vec3i local = t.rotation.inverse().apply(target.sub(t.handle()));
        Vec3i d = new Vec3i(Math.round((float)local.x()/t.scale.x()), Math.round((float)local.y()/t.scale.y()),
                Math.round((float)local.z()/t.scale.z()));
        return movePivot(t, d);
    }

    /** Where the input block {@code x} lands, its lowest cell when scaled (the evaluator's rule, for tests and the handle). */
    static Vec3i apply(Xform t, Vec3i x) {
        Vec3i q = x.sub(t.pivot);
        Vec3i scaled = new Vec3i(GraphEvaluator.scaledStart(q.x(),t.scale.x()), GraphEvaluator.scaledStart(q.y(),t.scale.y()),
                GraphEvaluator.scaledStart(q.z(),t.scale.z()));
        return t.rotation.apply(scaled).add(t.pivot).add(t.offset);
    }
}
