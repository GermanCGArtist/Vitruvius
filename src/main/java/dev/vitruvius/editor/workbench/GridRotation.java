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
}
