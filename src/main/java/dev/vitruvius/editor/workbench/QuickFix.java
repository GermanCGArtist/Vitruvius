package dev.vitruvius.editor.workbench;

import java.util.*;

/** Applies the corrections a {@link Diagnostic} may offer. Each returns the corrected curve; the editor previews it first. */
public final class QuickFix {
    private QuickFix() {}

    /** The corrected curve, or null when the points it names are gone or the correction does not concern the curve. */
    public static SplineData apply(SplineData data, Diagnostic.Fix fix) {
        List<Integer> at = fix.pointIds().stream().map(data::index).toList();
        if (at.contains(-1) || at.isEmpty()) return null;
        int first = at.getFirst(), last = at.getLast();
        return switch (fix.kind()) {
            case REMOVE_POINT, REMOVE_COLLINEAR -> data.size() <= 2 ? null : data.removed(fix.pointIds());
            case SNAP_TO_GRID -> {
                double step = fix.amount() > 0 ? fix.amount() : 1;
                Map<Integer,Vec3d> to = new LinkedHashMap<>();
                for (int i : at) {
                    Vec3d p = data.points().get(i);
                    to.put(data.ids().get(i), new Vec3d(SplineRouting.snap(p.x(), step, 0), SplineRouting.snap(p.y(), step, 0), SplineRouting.snap(p.z(), step, 0)));
                }
                yield data.moved(to);
            }
            case MATCH_ELEVATION -> {
                int from = at.size() > 1 ? first : last - 1;
                if (from < 0) yield null;
                yield data.moved(Map.of(data.ids().get(last), data.points().get(last).with(1, data.points().get(from).y())));
            }
            case INSERT_CORNER -> data.end(first) == last ? SplineRouting.corner(data, first) : null;
            // the rest of the route moves along, so its segments keep their lengths and directions
            case EXTEND_SEGMENT -> last == first + 1 ? data.shifted(last, data.vector(first).normalize().scale(fix.amount())) : null;
            // dropping the way back leaves the route at the turning point: the rest continues from there
            case REMOVE_RETRACE -> last != first + 1 || data.size() <= 2 ? null
                    : data.shifted(last + 1, data.points().get(first).sub(data.points().get(last))).removed(List.of(fix.pointIds().getLast()));
            case MOVE_SHAFT -> {
                if (at.size() < 3 || last != at.get(1) + 1) yield null;
                int turn = at.get(1);
                Vec3d shaft = data.vector(first).normalize();
                Vec3d on = first > 0 ? data.vector(first - 1) : Vec3d.ZERO;
                on = on.sub(shaft.scale(on.dot(shaft))).normalize();
                if (on.length() < .5) on = Math.abs(shaft.x()) > .5 ? new Vec3d(0, 0, 1) : new Vec3d(1, 0, 0);
                Vec3d step = on.scale(fix.amount() > 0 ? fix.amount() : 2);
                yield data.shifted(last, step).inserted(turn + 1, data.points().get(turn).add(step));
            }
            case SET_PARAMETER -> null;
        };
    }
}
