package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.workbench.SplineOptions.*;
import java.util.*;

/**
 * What a Curve node knows besides its points: the stable point IDs, Bezier tangents and how it may be edited. A curve handle
 * uses the editing part to set the rules for the curve it exposes.
 */
public final class SplineSpec implements Cloneable {
    public List<Integer> ids = new ArrayList<>();
    public int nextId;
    public Map<Integer,SplineData.Tangent> tangents = new TreeMap<>();
    public boolean bezier;
    public Routing routing = Routing.GRID;
    public Diagonal diagonal = Diagonal.WARN;
    public double snap = 1;
    public int targets = SplineOptions.DEFAULT_TARGETS, allowed = SplineOptions.ALL_ALLOWED, shown = SplineOptions.DEFAULT_SHOWN;
    /** Bits of the {@link SplineType}s allowed; 0 allows all. */
    public int types;
    /** Free movement stays on the level the point is on; height changes need the Y axis. */
    public boolean keepLevel = true;

    /** Curves saved before these settings existed keep behaving as they did: free, no rules. */
    static SplineSpec legacy() { SplineSpec s = new SplineSpec(); s.routing = Routing.FREE; return s; }

    public SplineSpec copy() {
        try {
            SplineSpec s = (SplineSpec) clone();
            s.ids = ids == null ? new ArrayList<>() : new ArrayList<>(ids);
            s.tangents = tangents == null ? new TreeMap<>() : new TreeMap<>(tangents);
            return s;
        } catch (CloneNotSupportedException e) { throw new AssertionError(e); }
    }
    void repair() {
        if (ids == null) ids = new ArrayList<>();
        if (tangents == null) tangents = new TreeMap<>();
        tangents.values().removeIf(Objects::isNull);
        if (routing == null) routing = Routing.FREE;
        if (diagonal == null) diagonal = Diagonal.WARN;
        if (!Double.isFinite(snap) || snap < 0) snap = 1;
    }
    public SplineOptions options() {
        EnumSet<SplineType> t = EnumSet.noneOf(SplineType.class);
        for (SplineType type : SplineType.values()) if (types == 0 || (types & 1 << type.ordinal()) != 0) t.add(type);
        return new SplineOptions(routing, diagonal, snap, targets, allowed, shown, keepLevel, t);
    }

    /** What kind of spline a Curve node makes. An orthogonal polyline is a polyline whose routing keeps it on the axes. */
    public static SplineType type(AssemblyGraph.Node n) {
        if (n.spline != null && n.spline.bezier) return SplineType.BEZIER;
        if (n.curveSmooth) return SplineType.CATMULL_ROM;
        return n.spline != null && n.spline.routing.orthogonal() ? SplineType.ORTHOGONAL : SplineType.POLYLINE;
    }
    public static void type(AssemblyGraph.Node n, SplineType type) {
        n.spline.bezier = type == SplineType.BEZIER;
        n.curveSmooth = type == SplineType.CATMULL_ROM;
        if (type == SplineType.ORTHOGONAL && !n.spline.routing.orthogonal()) n.spline.routing = Routing.ORTHOGONAL_3D;
        if (type == SplineType.POLYLINE && n.spline.routing.orthogonal()) n.spline.routing = Routing.GRID;
    }
}
