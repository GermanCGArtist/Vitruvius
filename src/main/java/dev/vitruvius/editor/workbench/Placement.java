package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;
import java.util.function.UnaryOperator;

/**
 * Where an annotation (guide, handle or diagnostic) made by one node ended up after the nodes downstream moved, turned or
 * mirrored the geometry it belongs to. The axes are orthonormal, so the inverse is the transpose. Annotations keep the
 * coordinates they were declared in and carry a frame, so a drag in the viewport maps back to the parameter's own space.
 */
public record Placement(Vec3d x, Vec3d y, Vec3d z, Vec3d origin) {
    public static final Placement IDENTITY = new Placement(new Vec3d(1,0,0), new Vec3d(0,1,0), new Vec3d(0,0,1), Vec3d.ZERO);

    /** The frame of a block move: quarter turns, mirrors and offsets on whole blocks. */
    public static Placement of(UnaryOperator<Vec3i> move) {
        Vec3d o = Vec3d.of(move.apply(Vec3i.ZERO));
        return new Placement(Vec3d.of(move.apply(new Vec3i(1,0,0))).sub(o), Vec3d.of(move.apply(new Vec3i(0,1,0))).sub(o),
                Vec3d.of(move.apply(new Vec3i(0,0,1))).sub(o), o);
    }

    public Vec3d direction(Vec3d d) { return x.scale(d.x()).add(y.scale(d.y())).add(z.scale(d.z())); }
    public Vec3d point(Vec3d p) { return direction(p).add(origin); }
    public Vec3d localDirection(Vec3d d) { return new Vec3d(d.dot(x), d.dot(y), d.dot(z)); }
    public Vec3d localPoint(Vec3d p) { return localDirection(p.sub(origin)); }

    /** This frame, then {@code outer}. */
    public Placement then(Placement outer) {
        if (this == IDENTITY) return outer;
        if (outer == IDENTITY) return this;
        return new Placement(outer.direction(x), outer.direction(y), outer.direction(z), outer.point(origin));
    }
}
