package dev.vitruvius.editor.workbench;

import java.util.*;

/**
 * What a graph says about its geometry without making blocks: guides, handles and diagnostics. They travel with the geometry
 * through every node, moved along with it, and nothing that places, bakes or exports blocks looks at them.
 */
public final class Annotations {
    public final List<Guide> guides = new ArrayList<>();
    public final List<Handle> handles = new ArrayList<>();
    public final List<Diagnostic> diagnostics = new ArrayList<>();
    public final List<RouteModel.ChannelSpec> paintChannels = new ArrayList<>();
    public final List<RouteModel.RouteDef> routes = new ArrayList<>();
    /** An Array of a thousand copies must not draw a thousand copies of every guide. */
    static final int MOST_GUIDES = 4096, MOST_HANDLES = 1024, MOST_DIAGNOSTICS = 1024;
    private final Set<Object> known = new HashSet<>();
    private final Set<String> knownChannels = new HashSet<>();
    private final Set<String> knownRoutes = new HashSet<>();
    private record GuideKey(Origin source, String id, Placement frame) {}

    public boolean isEmpty() {
        return guides.isEmpty() && handles.isEmpty() && diagnostics.isEmpty()
                && paintChannels.isEmpty() && routes.isEmpty();
    }

    /** The same guide at the same place is kept once. */
    public void add(Guide g) { if (guides.size() < MOST_GUIDES && known.add(new GuideKey(g.source(), g.id(), g.frame()))) guides.add(g); }
    /** One handle per ID and node: copies of an asset made by Array or Instance share the parameters of the first. */
    public void add(Handle h) { if (handles.size() < MOST_HANDLES && known.add(h.key())) handles.add(h); }
    public void add(Diagnostic d) { if (diagnostics.size() < MOST_DIAGNOSTICS && known.add(d.key())) diagnostics.add(d); }
    public void addChannel(RouteModel.ChannelSpec c) { if (c != null && knownChannels.add(c.id())) paintChannels.add(c); }
    public void addRoute(RouteModel.RouteDef r) { if (r != null && knownRoutes.add(r.id())) routes.add(r); }

    public void addAll(Annotations other, Placement frame) {
        if (other == this || other.isEmpty()) return;
        for (Guide g : other.guides) add(frame == Placement.IDENTITY ? g : g.moved(frame));
        for (Handle h : other.handles) add(frame == Placement.IDENTITY ? h : h.moved(frame));
        for (Diagnostic d : other.diagnostics) add(frame == Placement.IDENTITY ? d : d.moved(frame));
        for (RouteModel.ChannelSpec c : other.paintChannels) addChannel(c);
        for (RouteModel.RouteDef r : other.routes) addRoute(r);
    }
    void clear() {
        guides.clear(); handles.clear(); diagnostics.clear();
        paintChannels.clear(); routes.clear();
        known.clear(); knownChannels.clear(); knownRoutes.clear();
    }
    /** Decides again which findings stop placement. */
    void gate(CheckSpec.Gate gate) {
        diagnostics.replaceAll(d -> d.blocking(switch (gate) {
            case ERRORS -> d.severity() == Diagnostic.Severity.ERROR;
            case WARNINGS -> d.severity() != Diagnostic.Severity.INFO;
            case NEVER -> false;
        }));
    }
    void clearDiagnostics(Origin source) {
        diagnostics.removeIf(d -> Objects.equals(d.source(), source) && known.remove(d.key()));
    }
    void clearHandles(Origin source) { handles.removeIf(h -> Objects.equals(h.source, source) && known.remove(h.key())); }
    void clearGuides(Origin source) {
        guides.removeIf(g -> Objects.equals(g.source(), source) && known.remove(new GuideKey(g.source(), g.id(), g.frame())));
    }
    /**
     * These annotations as a linked file's: the nodes behind them belong to another document, so its handles are left out and
     * its findings point at the node that links the file.
     */
    Annotations foreign(Origin link) {
        Annotations out = new Annotations();
        for (Guide g : guides) out.add(g);
        for (Diagnostic d : diagnostics) out.add(new Diagnostic((d.source() == null ? "" : d.source().node() + ":") + d.id(), d.severity(), d.title(), d.message(),
                link, null, d.points(), List.of(), d.segments(), d.positions(), d.bounds(), d.suggestion(), List.of(), d.blocks(), d.frame()));
        return out;
    }

    /** Settings of the validation nodes. */
    public static final class CheckSpec implements Cloneable {
        public enum Kind {
            CURVE("Validate Curve"), SEGMENT_LENGTH("Validate Segment Length"), ORTHOGONAL("Validate Orthogonal"), OVERLAP("Detect Overlap"),
            SELF_INTERSECTION("Detect Self Intersection"), CLEARANCE("Check Clearance"), BOUNDS("Check Bounds"), BLOCK_SUPPORT("Check Block Support"),
            CONNECTION("Validate Connection"), REPORT_WARNING("Report Warning"), REPORT_ERROR("Report Error"),
            HEADROOM("Check Headroom"), FLOATING_BLOCKS("Check Floating Blocks"),
            MERGE_OVERLAPS("Check Merge Overlaps"), BOT_SAFETY("Manhattan Bot Safety");
            public final String label;
            Kind(String label) { this.label = label; }
            public boolean curve() { return ordinal() <= CLEARANCE.ordinal(); }
            public boolean report() { return this == REPORT_WARNING || this == REPORT_ERROR; }
        }
        /** Validation Gate: what stops placement. */
        public enum Gate {
            ERRORS("Errors"), WARNINGS("Errors and warnings"), NEVER("Nothing (report only)");
            public final String label;
            Gate(String label) { this.label = label; }
        }
        public Kind kind = Kind.CURVE;
        public Diagnostic.Severity severity = Diagnostic.Severity.ERROR;
        public Gate gate = Gate.ERRORS;
        public String title = "", message = "", suggestion = "", role = "input";
        public CheckSpec copy() { try { return (CheckSpec) clone(); } catch (CloneNotSupportedException e) { throw new AssertionError(e); } }
        void repair() {
            if (kind == null) kind = Kind.CURVE;
            if (severity == null) severity = Diagnostic.Severity.ERROR;
            if (gate == null) gate = Gate.ERRORS;
            if (title == null) title = "";
            if (message == null) message = "";
            if (suggestion == null) suggestion = "";
            if (role == null) role = "input";
        }
    }
}
