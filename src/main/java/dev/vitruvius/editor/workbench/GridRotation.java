package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;

/** Quarter turns about the block origin, applied around X, then Y, then Z. */
public record GridRotation(int x, int y, int z) {
    public static final GridRotation NONE = new GridRotation(0,0,0);

    public GridRotation {
        x = Math.floorMod(x,4);
        y = Math.floorMod(y,4);
        z = Math.floorMod(z,4);
    }

    private static final Vec3i[] BASIS = {new Vec3i(1,0,0),new Vec3i(0,1,0),new Vec3i(0,0,1)};

    /**
     * This rotation followed by {@code turns} quarter turns about the world axis {@code axis} (0 X, 1 Y, 2 Z), counted
     * right-handed: positive turns go anticlockwise seen from the axis' positive end. A single turn of this record is
     * clockwise, so one right-handed turn is three of its own.
     */
    public GridRotation thenTurn(int axis, int turns) {
        int t = Math.floorMod(-turns,4);
        GridRotation turn = new GridRotation(axis == 0 ? t : 0, axis == 1 ? t : 0, axis == 2 ? t : 0);
        return find(v -> turn.apply(apply(v)));
    }

    /** The rotation that undoes this one. */
    public GridRotation inverse() {
        // the inverse of a rotation matrix is its transpose: e_i goes where the i-th components of R's columns point
        Vec3i[] cols = {apply(BASIS[0]),apply(BASIS[1]),apply(BASIS[2])};
        return find(v -> new Vec3i(cols[0].x()*v.x()+cols[0].y()*v.y()+cols[0].z()*v.z(),
                cols[1].x()*v.x()+cols[1].y()*v.y()+cols[1].z()*v.z(),
                cols[2].x()*v.x()+cols[2].y()*v.y()+cols[2].z()*v.z()));
    }

    /**
     * The X, Y, Z turns that move the axes as {@code target} does (every quarter-turn rotation has some), with the
     * fewest turns, so a half turn about Y reads Y 180 and not X 180 and Z 180.
     */
    private static GridRotation find(java.util.function.UnaryOperator<Vec3i> target) {
        GridRotation best = null;
        int bestCost = Integer.MAX_VALUE;
        for (int x=0;x<4;x++) for (int y=0;y<4;y++) for (int z=0;z<4;z++) {
            GridRotation r = new GridRotation(x,y,z);
            boolean same = true;
            for (Vec3i e : BASIS) same &= r.apply(e).equals(target.apply(e));
            int cost = Math.min(x,4-x)+Math.min(y,4-y)+Math.min(z,4-z);
            if (same && cost < bestCost) { best = r; bestCost = cost; }
        }
        if (best == null) throw new AssertionError("not a quarter-turn rotation");
        return best;
    }

    public Vec3i apply(Vec3i position) {
        Vec3i p = position;
        for (int i=0;i<x;i++) p = new Vec3i(p.x(),p.z(),-p.y());
        for (int i=0;i<y;i++) p = new Vec3i(-p.z(),p.y(),p.x());
        for (int i=0;i<z;i++) p = new Vec3i(p.y(),-p.x(),p.z());
        return p;
    }
}
