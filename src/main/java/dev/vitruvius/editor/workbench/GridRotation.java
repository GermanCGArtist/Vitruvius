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

    public Vec3i apply(Vec3i position) {
        Vec3i p = position;
        for (int i=0;i<x;i++) p = new Vec3i(p.x(),p.z(),-p.y());
        for (int i=0;i<y;i++) p = new Vec3i(-p.z(),p.y(),p.x());
        for (int i=0;i<z;i++) p = new Vec3i(p.y(),-p.x(),p.z());
        return p;
    }

    /** Exact floating-point quarter turns about the origin for half-integer pivots without rounding drift. */
    public Vec3d apply(Vec3d position) {
        double px = position.x(), py = position.y(), pz = position.z();
        for (int i = 0; i < x; i++) {
            double ny = pz, nz = -py;
            py = ny; pz = nz;
        }
        for (int i = 0; i < y; i++) {
            double nx = -pz, nz = px;
            px = nx; pz = nz;
        }
        for (int i = 0; i < z; i++) {
            double nx = py, ny = -px;
            px = nx; py = ny;
        }
        return new Vec3d(px + 0.0, py + 0.0, pz + 0.0);
    }
}
