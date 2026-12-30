package dev.vitruvius.editor.workbench;

import com.google.gson.*;
import java.util.*;

/**
 * Asset-agnostic route, anchor, typed channel, and sparse paint model.
 * No asset-specific names (e.g. CloverFlex) live here; HDAs declare routes and typed channels dynamically.
 * Stored in {@code AssemblyNode.paramOverrides} under {@link #OVERRIDE_KEY} so edits are undoable and
 * backward-compatible with existing {@code .vproj} and {@code .lasm} files.
 */
public final class RouteModel {
    private RouteModel() {}

    /** Reserved key inside {@code AssemblyNode.paramOverrides} holding serialized {@link PaintData}. */
    public static final String OVERRIDE_KEY = "__vitruvius_route_paint";

    public static final String CHANNEL_STRUCTURE_MODE = "structure_mode";
    public static final String CHANNEL_GRADE_OFFSET = "grade_offset";
    public static final String CHANNEL_EMBANKMENT_DEPTH = "embankment_depth";
    public static final String CHANNEL_EMBANKMENT_SLOPE = "embankment_slope";
    public static final String CHANNEL_PORTAL_MASK = "portal_mask";

    /** Channel data types exposed to HDAs, paint UI, and Python. */
    public enum ChannelKind { SCALAR, NUMERIC_TARGET, MASK, ENUM }

    /** Deterministic blend rules for overlapping paint spans on the same route & channel. */
    public enum BlendRule { REPLACE, ADD, MAX, MIN, SMOOTH, CONFIDENCE }

    /** Falloff curve shapes for brush strokes. Categorical channels default to {@link #HARD}. */
    public enum Falloff { HARD, LINEAR, SMOOTH, CONSTANT }

    /** A stable anchor along a route (junction, fork, merge, curve control point, or endpoint). */
    public record Anchor(String id, double s, Vec3d localPos, String kind) {
        public Anchor(String id, double s, Vec3d localPos) {
            this(id, s, localPos, "control");
        }
        public Anchor {
            if (id == null || id.isBlank()) throw new IllegalArgumentException("Anchor id must not be blank");
            localPos = localPos == null ? Vec3d.ZERO : localPos;
            kind = kind == null ? "control" : kind;
        }
    }

    /** Definition of a single asset-local route (carriageway, axis, loop, ramp, collector, wall, etc.). */
    public record RouteDef(
            String id,
            String label,
            String group,
            String pairedRouteId,
            double length,
            List<Anchor> anchors,
            List<Vec3d> polyline
    ) {
        public RouteDef {
            if (id == null || id.isBlank()) throw new IllegalArgumentException("Route id must not be blank");
            label = label == null || label.isBlank() ? id : label;
            group = group == null ? "" : group;
            pairedRouteId = pairedRouteId == null ? "" : pairedRouteId;
            length = Math.max(0.0, length);
            anchors = anchors == null ? List.of() : List.copyOf(anchors);
            polyline = polyline == null ? List.of() : List.copyOf(polyline);
        }

        public Anchor findAnchor(String anchorId) {
            if (anchorId == null || anchorId.isEmpty()) return null;
            for (var a : anchors) if (a.id().equals(anchorId)) return a;
            return null;
        }

        /** Resolves an anchor-relative coordinate to distance along this route in blocks. */
        public double resolveDistance(String anchorId, double offset) {
            var a = findAnchor(anchorId);
            double s = (a != null ? a.s() : 0.0) + offset;
            return Math.clamp(s, 0.0, Math.max(0.0, length));
        }

        /** Nearest anchor to {@code s} for stable storage of new paint spans. */
        public Anchor nearestAnchor(double s) {
            if (anchors.isEmpty()) return null;
            Anchor best = anchors.getFirst();
            double bestDist = Math.abs(best.s() - s);
            for (int i = 1; i < anchors.size(); i++) {
                var a = anchors.get(i);
                double d = Math.abs(a.s() - s);
                if (d < bestDist) { bestDist = d; best = a; }
            }
            return best;
        }

        /** Samples local 3D point at distance {@code s} along the route polyline. */
        public Vec3d positionAt(double s) {
            if (polyline.isEmpty()) return Vec3d.ZERO;
            if (polyline.size() == 1 || s <= 0) return polyline.getFirst();
            double rem = s;
            for (int i = 1; i < polyline.size(); i++) {
                Vec3d a = polyline.get(i - 1), b = polyline.get(i);
                double seg = a.distance(b);
                if (seg > 1e-9 && rem <= seg) {
                    return a.add(b.sub(a).scale(rem / seg));
                }
                rem -= seg;
            }
            return polyline.getLast();
        }
    }

    /** Typed paint channel specification declared by an HDA. */
    public record ChannelSpec(
            String id,
            String name,
            String units,
            ChannelKind kind,
            double min,
            double max,
            double defaultValue,
            List<String> enumValues,
            BlendRule blend,
            Set<String> applicableRoutes
    ) {
        public ChannelSpec {
            if (id == null || id.isBlank()) throw new IllegalArgumentException("Channel id must not be blank");
            name = name == null || name.isBlank() ? id : name;
            units = units == null ? "" : units;
            kind = kind == null ? ChannelKind.SCALAR : kind;
            enumValues = enumValues == null ? List.of() : List.copyOf(enumValues);
            blend = blend == null ? (kind == ChannelKind.ENUM ? BlendRule.CONFIDENCE : BlendRule.REPLACE) : blend;
            applicableRoutes = applicableRoutes == null ? Set.of() : Set.copyOf(applicableRoutes);
        }

        public boolean appliesTo(String routeId) {
            return applicableRoutes.isEmpty() || applicableRoutes.contains(routeId);
        }

        public double clamp(double v) {
            if (!Double.isFinite(v)) return defaultValue;
            if (kind == ChannelKind.MASK) return Math.clamp(v, 0.0, 1.0);
            if (kind == ChannelKind.ENUM && !enumValues.isEmpty()) {
                return Math.clamp(Math.rint(v), 0.0, enumValues.size() - 1);
            }
            return Math.clamp(v, Math.min(min, max), Math.max(min, max));
        }

        public String enumLabel(double v) {
            if (kind != ChannelKind.ENUM || enumValues.isEmpty()) return Double.toString(v);
            int idx = Math.clamp((int) Math.rint(v), 0, enumValues.size() - 1);
            return enumValues.get(idx);
        }

        public Falloff defaultFalloff() {
            return kind == ChannelKind.ENUM || kind == ChannelKind.MASK ? Falloff.HARD : Falloff.SMOOTH;
        }
    }

    /**
     * A sparse painted interval along a single route & channel.
     * Bounds are stored relative to named anchors ({@code startAnchor + startOffset} .. {@code endAnchor + endOffset})
     * so curve edits, lane widening, and merge relocation keep paint attached.
     */
    public record PaintSpan(
            String id,
            String routeId,
            String channelId,
            String startAnchor,
            double startOffset,
            String endAnchor,
            double endOffset,
            double value,
            double confidence,
            Falloff falloff,
            double featherIn,
            double featherOut,
            int layer,
            String label
    ) {
        public PaintSpan(
                String routeId,
                String channelId,
                String startAnchor,
                double startOffset,
                String endAnchor,
                double endOffset,
                double value,
                double confidence,
                Falloff falloff
        ) {
            this(UUID.randomUUID().toString(), routeId, channelId,
                    startAnchor == null ? "" : startAnchor, startOffset,
                    endAnchor == null ? "" : endAnchor, endOffset,
                    value, confidence, falloff, 0.0, 0.0, 0, "");
        }

        public PaintSpan {
            id = (id == null || id.isBlank()) ? UUID.randomUUID().toString() : id;
            if (routeId == null || routeId.isBlank()) throw new IllegalArgumentException("routeId required");
            if (channelId == null || channelId.isBlank()) throw new IllegalArgumentException("channelId required");
            startAnchor = startAnchor == null ? "" : startAnchor;
            endAnchor = endAnchor == null ? "" : endAnchor;
            confidence = Double.isFinite(confidence) ? Math.clamp(confidence, 0.0, 1.0) : 1.0;
            falloff = falloff == null ? Falloff.HARD : falloff;
            featherIn = Math.max(0.0, featherIn);
            featherOut = Math.max(0.0, featherOut);
            label = label == null ? "" : label;
        }

        /** Evaluates span weight in [0, 1] at resolved distance {@code s} given resolved [lo, hi]. */
        public double weightAt(double s, double lo, double hi) {
            if (lo > hi) { double t = lo; lo = hi; hi = t; }
            if (s < lo - 1e-6 || s > hi + 1e-6) return 0.0;
            if (falloff == Falloff.HARD || falloff == Falloff.CONSTANT || hi - lo < 1e-6) {
                return confidence;
            }
            double w = 1.0;
            if (featherIn > 0.0 && s < lo + featherIn) {
                w = Math.min(w, shape(Math.clamp((s - lo) / featherIn, 0.0, 1.0), falloff));
            }
            if (featherOut > 0.0 && s > hi - featherOut) {
                w = Math.min(w, shape(Math.clamp((hi - s) / featherOut, 0.0, 1.0), falloff));
            }
            return w * confidence;
        }

        private static double shape(double t, Falloff f) {
            return switch (f) {
                case SMOOTH -> t * t * (3.0 - 2.0 * t);
                case LINEAR -> t;
                case HARD, CONSTANT -> 1.0;
            };
        }
    }

    /** A draggable elevation key on a route's longitudinal vertical profile. */
    public record VerticalKey(
            String id,
            String routeId,
            String anchorId,
            double offset,
            double deckY,
            boolean lockY,
            Double slope,
            boolean lockSlope
    ) {
        public VerticalKey(String routeId, String anchorId, double offset, double deckY, boolean lockY, Double slope, boolean lockSlope) {
            this(UUID.randomUUID().toString(), routeId, anchorId, offset, deckY, lockY, slope, lockSlope);
        }
        public VerticalKey {
            id = (id == null || id.isBlank()) ? UUID.randomUUID().toString() : id;
            anchorId = anchorId == null ? "" : anchorId;
        }
    }

    /** Central vertical alignment parameters for a highway/corridor assembly. */
    public record ElevationConfig(
            boolean useLegacyProfile,
            int datumWorldY,
            int lowerBaseY,
            int upperCrossingY,
            int upperStartEndY,
            int upperFinishEndY,
            int upperHoldStart,
            int upperHoldFinish,
            int lowerStartEndY,
            int lowerFinishEndY,
            int lowerHoldStart,
            int lowerHoldFinish,
            int maxGradeRun,
            int gradeTransitionLength,
            int minCrossingClearance
    ) {
        public ElevationConfig() {
            this(true, 14, 0, 10, 0, 0, 96, 96, 0, 0, 0, 0, 6, 12, 7);
        }
        public ElevationConfig {
            upperHoldStart = Math.max(0, upperHoldStart);
            upperHoldFinish = Math.max(0, upperHoldFinish);
            lowerHoldStart = Math.max(0, lowerHoldStart);
            lowerHoldFinish = Math.max(0, lowerHoldFinish);
            maxGradeRun = Math.max(1, maxGradeRun);
            gradeTransitionLength = Math.max(0, gradeTransitionLength);
            minCrossingClearance = Math.max(1, minCrossingClearance);
        }
    }

    /** Warning raised when a topology edit leaves a paint span ambiguous; never silently moves paint. */
    public record TopologyWarning(String spanId, String routeId, String reason, String suggestedAction) {}

    /** Dirty distance interval for incremental preview rebuilds. */
    public record DirtyRange(String routeId, double startS, double endS) {
        public DirtyRange expand(double pad, double maxLen) {
            return new DirtyRange(routeId, Math.max(0.0, startS - pad), Math.min(maxLen, endS + pad));
        }
    }

    /** Immutable per-instance paint, vertical-profile, embankment, and fallback state. */
    public record PaintData(
            long revision,
            Map<String, List<PaintSpan>> spansByRoute,
            Map<String, List<VerticalKey>> verticalKeysByRoute,
            Set<String> lockedRoutes,
            Set<String> hiddenRoutes,
            String isolatedRoute,
            Integer fallbackWorldY,
            boolean useWorldFallback,
            AlignmentData.EmbankmentSettings embankment,
            ElevationConfig elevation,
            List<TopologyWarning> topologyWarnings,
            List<DirtyRange> lastDirtyRanges
    ) {
        public static final PaintData EMPTY = new PaintData(
                0L, Map.of(), Map.of(), Set.of(), Set.of(), null,
                null, false, new AlignmentData.EmbankmentSettings(), new ElevationConfig(),
                List.of(), List.of()
        );

        public PaintData {
            var copySpans = new LinkedHashMap<String, List<PaintSpan>>();
            if (spansByRoute != null) {
                for (var e : spansByRoute.entrySet()) {
                    if (e.getValue() != null && !e.getValue().isEmpty()) {
                        copySpans.put(e.getKey(), List.copyOf(e.getValue()));
                    }
                }
            }
            spansByRoute = Collections.unmodifiableMap(copySpans);
            var copyKeys = new LinkedHashMap<String, List<VerticalKey>>();
            if (verticalKeysByRoute != null) {
                for (var e : verticalKeysByRoute.entrySet()) {
                    if (e.getValue() != null && !e.getValue().isEmpty()) {
                        copyKeys.put(e.getKey(), List.copyOf(e.getValue()));
                    }
                }
            }
            verticalKeysByRoute = Collections.unmodifiableMap(copyKeys);
            lockedRoutes = lockedRoutes == null ? Set.of() : Set.copyOf(lockedRoutes);
            hiddenRoutes = hiddenRoutes == null ? Set.of() : Set.copyOf(hiddenRoutes);
            embankment = embankment == null ? new AlignmentData.EmbankmentSettings() : embankment;
            elevation = elevation == null ? new ElevationConfig() : elevation;
            topologyWarnings = topologyWarnings == null ? List.of() : List.copyOf(topologyWarnings);
            lastDirtyRanges = lastDirtyRanges == null ? List.of() : List.copyOf(lastDirtyRanges);
        }

        public boolean isEmpty() {
            return spansByRoute.isEmpty() && verticalKeysByRoute.isEmpty()
                    && lockedRoutes.isEmpty() && hiddenRoutes.isEmpty()
                    && isolatedRoute == null && fallbackWorldY == null && !useWorldFallback
                    && elevation.useLegacyProfile() && topologyWarnings.isEmpty();
        }

        public List<PaintSpan> spans(String routeId) {
            return spansByRoute.getOrDefault(routeId, List.of());
        }

        public List<PaintSpan> spans(String routeId, String channelId) {
            var list = spans(routeId);
            if (list.isEmpty()) return List.of();
            var out = new ArrayList<PaintSpan>();
            for (var s : list) if (s.channelId().equals(channelId)) out.add(s);
            return out;
        }

        public List<VerticalKey> verticalKeys(String routeId) {
            return verticalKeysByRoute.getOrDefault(routeId, List.of());
        }

        public boolean isLocked(String routeId) { return lockedRoutes.contains(routeId); }
        public boolean isHidden(String routeId) { return hiddenRoutes.contains(routeId); }
        public boolean isVisible(String routeId) {
            if (isolatedRoute != null && !isolatedRoute.isEmpty()) return isolatedRoute.equals(routeId);
            return !hiddenRoutes.contains(routeId);
        }

        public PaintData withSpan(PaintSpan span, double dirtyStart, double dirtyEnd) {
            if (isLocked(span.routeId())) return this;
            var next = new LinkedHashMap<>(spansByRoute);
            var list = new ArrayList<>(next.getOrDefault(span.routeId(), List.of()));
            list.add(span);
            next.put(span.routeId(), list);
            return new PaintData(revision + 1, next, verticalKeysByRoute, lockedRoutes, hiddenRoutes,
                    isolatedRoute, fallbackWorldY, useWorldFallback, embankment, elevation,
                    topologyWarnings, List.of(new DirtyRange(span.routeId(), dirtyStart, dirtyEnd)));
        }

        /** Erases paint on a route/channel within [startS, endS], revealing auto or earlier layers. */
        public PaintData eraseInterval(RouteDef route, String channelId, double startS, double endS) {
            if (isLocked(route.id())) return this;
            double lo = Math.min(startS, endS), hi = Math.max(startS, endS);
            var next = new LinkedHashMap<>(spansByRoute);
            var list = next.get(route.id());
            if (list == null || list.isEmpty()) return this;
            var kept = new ArrayList<PaintSpan>();
            for (var sp : list) {
                if (!sp.channelId().equals(channelId)) { kept.add(sp); continue; }
                double a = route.resolveDistance(sp.startAnchor(), sp.startOffset());
                double b = route.resolveDistance(sp.endAnchor(), sp.endOffset());
                if (a > b) { double t = a; a = b; b = t; }
                if (b < lo || a > hi) { kept.add(sp); continue; }
                if (a < lo) {
                    var endA = route.nearestAnchor(lo);
                    kept.add(new PaintSpan(null, sp.routeId(), sp.channelId(),
                            sp.startAnchor(), sp.startOffset(),
                            endA == null ? "" : endA.id(), endA == null ? lo : lo - endA.s(),
                            sp.value(), sp.confidence(), sp.falloff(), sp.featherIn(), 0.0, sp.layer(), sp.label()));
                }
                if (b > hi) {
                    var startB = route.nearestAnchor(hi);
                    kept.add(new PaintSpan(null, sp.routeId(), sp.channelId(),
                            startB == null ? "" : startB.id(), startB == null ? hi : hi - startB.s(),
                            sp.endAnchor(), sp.endOffset(),
                            sp.value(), sp.confidence(), sp.falloff(), 0.0, sp.featherOut(), sp.layer(), sp.label()));
                }
            }
            if (kept.isEmpty()) next.remove(route.id());
            else next.put(route.id(), kept);
            return new PaintData(revision + 1, next, verticalKeysByRoute, lockedRoutes, hiddenRoutes,
                    isolatedRoute, fallbackWorldY, useWorldFallback, embankment, elevation,
                    topologyWarnings, List.of(new DirtyRange(route.id(), lo, hi)));
        }

        public PaintData clearChannel(String routeId, String channelId) {
            if (isLocked(routeId)) return this;
            var next = new LinkedHashMap<>(spansByRoute);
            var list = next.get(routeId);
            if (list == null) return this;
            var kept = new ArrayList<PaintSpan>();
            for (var sp : list) if (!sp.channelId().equals(channelId)) kept.add(sp);
            if (kept.isEmpty()) next.remove(routeId);
            else next.put(routeId, kept);
            return new PaintData(revision + 1, next, verticalKeysByRoute, lockedRoutes, hiddenRoutes,
                    isolatedRoute, fallbackWorldY, useWorldFallback, embankment, elevation,
                    topologyWarnings, List.of(new DirtyRange(routeId, 0, Double.MAX_VALUE)));
        }

        /** Inverts a MASK channel across the given route. */
        public PaintData invertMask(RouteDef route, String channelId) {
            if (isLocked(route.id())) return this;
            double len = route.length();
            boolean[] painted = new boolean[(int) Math.ceil(len) + 1];
            for (var sp : spans(route.id(), channelId)) {
                double a = route.resolveDistance(sp.startAnchor(), sp.startOffset());
                double b = route.resolveDistance(sp.endAnchor(), sp.endOffset());
                if (a > b) { double t = a; a = b; b = t; }
                for (int s = (int) Math.floor(a); s <= Math.min(painted.length - 1, (int) Math.ceil(b)); s++) {
                    if (sp.value() >= 0.5) painted[s] = true;
                }
            }
            var cleared = clearChannel(route.id(), channelId);
            var added = new ArrayList<PaintSpan>();
            int runStart = -1;
            for (int s = 0; s <= painted.length; s++) {
                boolean want = s < painted.length && !painted[s];
                if (want && runStart < 0) runStart = s;
                else if (!want && runStart >= 0) {
                    var a0 = route.nearestAnchor(runStart);
                    var a1 = route.nearestAnchor(s - 1);
                    added.add(new PaintSpan(route.id(), channelId,
                            a0 == null ? "" : a0.id(), a0 == null ? runStart : runStart - a0.s(),
                            a1 == null ? "" : a1.id(), a1 == null ? s - 1 : (s - 1) - a1.s(),
                            1.0, 1.0, Falloff.HARD));
                    runStart = -1;
                }
            }
            var next = new LinkedHashMap<>(cleared.spansByRoute);
            var list = new ArrayList<>(next.getOrDefault(route.id(), List.of()));
            list.addAll(added);
            if (list.isEmpty()) next.remove(route.id());
            else next.put(route.id(), list);
            return new PaintData(revision + 1, next, verticalKeysByRoute, lockedRoutes, hiddenRoutes,
                    isolatedRoute, fallbackWorldY, useWorldFallback, embankment, elevation,
                    topologyWarnings, List.of(new DirtyRange(route.id(), 0, len)));
        }

        public PaintData withLock(String routeId, boolean locked) {
            var set = new LinkedHashSet<>(lockedRoutes);
            if (locked) set.add(routeId); else set.remove(routeId);
            return new PaintData(revision + 1, spansByRoute, verticalKeysByRoute, set, hiddenRoutes,
                    isolatedRoute, fallbackWorldY, useWorldFallback, embankment, elevation,
                    topologyWarnings, lastDirtyRanges);
        }

        public PaintData withHidden(String routeId, boolean hidden) {
            var set = new LinkedHashSet<>(hiddenRoutes);
            if (hidden) set.add(routeId); else set.remove(routeId);
            return new PaintData(revision + 1, spansByRoute, verticalKeysByRoute, lockedRoutes, set,
                    isolatedRoute, fallbackWorldY, useWorldFallback, embankment, elevation,
                    topologyWarnings, lastDirtyRanges);
        }

        public PaintData withIsolated(String routeId) {
            return new PaintData(revision + 1, spansByRoute, verticalKeysByRoute, lockedRoutes, hiddenRoutes,
                    routeId, fallbackWorldY, useWorldFallback, embankment, elevation,
                    topologyWarnings, lastDirtyRanges);
        }

        public PaintData withFallbackWorldY(Integer worldY, boolean enabled) {
            return new PaintData(revision + 1, spansByRoute, verticalKeysByRoute, lockedRoutes, hiddenRoutes,
                    isolatedRoute, worldY, enabled, embankment, elevation,
                    topologyWarnings, List.of());
        }

        public PaintData withEmbankment(AlignmentData.EmbankmentSettings nextEmb) {
            return new PaintData(revision + 1, spansByRoute, verticalKeysByRoute, lockedRoutes, hiddenRoutes,
                    isolatedRoute, fallbackWorldY, useWorldFallback, nextEmb, elevation,
                    topologyWarnings, List.of());
        }

        public PaintData withElevation(ElevationConfig nextElev) {
            return new PaintData(revision + 1, spansByRoute, verticalKeysByRoute, lockedRoutes, hiddenRoutes,
                    isolatedRoute, fallbackWorldY, useWorldFallback, embankment, nextElev,
                    topologyWarnings, List.of());
        }

        public PaintData withVerticalKey(VerticalKey key) {
            if (isLocked(key.routeId())) return this;
            var next = new LinkedHashMap<>(verticalKeysByRoute);
            var list = new ArrayList<>(next.getOrDefault(key.routeId(), List.of()));
            list.removeIf(k -> k.id().equals(key.id()));
            list.add(key);
            next.put(key.routeId(), list);
            return new PaintData(revision + 1, spansByRoute, next, lockedRoutes, hiddenRoutes,
                    isolatedRoute, fallbackWorldY, useWorldFallback, embankment, elevation,
                    topologyWarnings, List.of(new DirtyRange(key.routeId(), 0, Double.MAX_VALUE)));
        }

        /**
         * Explicit user reassignment of an ambiguous paint span to another route.
         * Never called automatically during topology edits.
         */
        public PaintData reassignSpan(String spanId, String targetRouteId) {
            var next = new LinkedHashMap<>(spansByRoute);
            PaintSpan found = null;
            for (var e : next.entrySet()) {
                var list = new ArrayList<>(e.getValue());
                var it = list.iterator();
                while (it.hasNext()) {
                    var sp = it.next();
                    if (sp.id().equals(spanId)) {
                        found = sp;
                        it.remove();
                        break;
                    }
                }
                if (found != null) {
                    if (list.isEmpty()) next.remove(e.getKey());
                    else next.put(e.getKey(), list);
                    break;
                }
            }
            if (found == null) return this;
            var targetList = new ArrayList<>(next.getOrDefault(targetRouteId, List.of()));
            targetList.add(new PaintSpan(found.id(), targetRouteId, found.channelId(),
                    found.startAnchor(), found.startOffset(), found.endAnchor(), found.endOffset(),
                    found.value(), found.confidence(), found.falloff(), found.featherIn(), found.featherOut(),
                    found.layer(), found.label()));
            next.put(targetRouteId, targetList);
            var warnings = new ArrayList<>(topologyWarnings);
            warnings.removeIf(w -> w.spanId().equals(spanId));
            return new PaintData(revision + 1, next, verticalKeysByRoute, lockedRoutes, hiddenRoutes,
                    isolatedRoute, fallbackWorldY, useWorldFallback, embankment, elevation,
                    warnings, List.of(new DirtyRange(targetRouteId, 0, Double.MAX_VALUE)));
        }

        /** Resolves fallback surface Y in assembly-local coordinates, or returns {@code legacyLocalDefault}. */
        public int resolveFallbackLocalY(int legacyLocalDefault, int instanceWorldY) {
            if (useWorldFallback && fallbackWorldY != null) {
                return TerrainProfile.worldToLocalY(fallbackWorldY, instanceWorldY);
            }
            return legacyLocalDefault;
        }
    }

    // ------------------------------------------------------------------ topology remapping

    /**
     * Remaps paint spans when a route's geometry or anchors change (XZ edit, lane widening, merge relocation).
     * Surviving anchor-relative spans stay attached to their anchors; missing anchors emit {@link TopologyWarning}
     * instead of silently dropping or transferring paint to another carriageway.
     */
    public static PaintData remapOnRouteEdit(PaintData data, RouteDef oldRoute, RouteDef newRoute) {
        var spans = data.spans(oldRoute.id());
        if (spans.isEmpty()) return data;
        var nextSpans = new LinkedHashMap<>(data.spansByRoute());
        var warnings = new ArrayList<>(data.topologyWarnings());
        warnings.removeIf(w -> w.routeId().equals(oldRoute.id()));
        var kept = new ArrayList<PaintSpan>();
        for (var sp : spans) {
            boolean startMissing = !sp.startAnchor().isEmpty() && newRoute.findAnchor(sp.startAnchor()) == null;
            boolean endMissing = !sp.endAnchor().isEmpty() && newRoute.findAnchor(sp.endAnchor()) == null;
            if (startMissing || endMissing) {
                warnings.add(new TopologyWarning(
                        sp.id(),
                        oldRoute.id(),
                        "Anchor removed or renamed (" + (startMissing ? sp.startAnchor() : sp.endAnchor()) + ")",
                        "Reassign or re-anchor span '" + (sp.label().isEmpty() ? sp.channelId() : sp.label()) + "'"
                ));
                // Keep span clamped to its original route ID — never silently move to another carriageway.
                double a = oldRoute.resolveDistance(sp.startAnchor(), sp.startOffset());
                double b = oldRoute.resolveDistance(sp.endAnchor(), sp.endOffset());
                double na = Math.clamp(a, 0.0, newRoute.length());
                double nb = Math.clamp(b, 0.0, newRoute.length());
                var a0 = newRoute.nearestAnchor(na);
                var a1 = newRoute.nearestAnchor(nb);
                kept.add(new PaintSpan(sp.id(), sp.routeId(), sp.channelId(),
                        a0 == null ? "" : a0.id(), a0 == null ? na : na - a0.s(),
                        a1 == null ? "" : a1.id(), a1 == null ? nb : nb - a1.s(),
                        sp.value(), sp.confidence(), sp.falloff(), sp.featherIn(), sp.featherOut(),
                        sp.layer(), sp.label()));
            } else {
                kept.add(sp);
            }
        }
        nextSpans.put(oldRoute.id(), kept);
        return new PaintData(data.revision() + 1, nextSpans, data.verticalKeysByRoute(),
                data.lockedRoutes(), data.hiddenRoutes(), data.isolatedRoute(),
                data.fallbackWorldY(), data.useWorldFallback(), data.embankment(), data.elevation(),
                warnings, List.of(new DirtyRange(newRoute.id(), 0, newRoute.length())));
    }

    /** Remaps paint spans when a route's curve direction is reversed (mirrors offsets around each anchor / length). */
    public static PaintData remapOnReverse(PaintData data, RouteDef oldRoute) {
        var spans = data.spans(oldRoute.id());
        if (spans.isEmpty()) return data;
        double len = oldRoute.length();
        var nextSpans = new LinkedHashMap<>(data.spansByRoute());
        var reversed = new ArrayList<PaintSpan>(spans.size());
        for (var sp : spans) {
            double a = oldRoute.resolveDistance(sp.startAnchor(), sp.startOffset());
            double b = oldRoute.resolveDistance(sp.endAnchor(), sp.endOffset());
            double ra = len - b;
            double rb = len - a;
            String sa = sp.endAnchor();
            String ea = sp.startAnchor();
            double so = sa.isEmpty() ? ra : -sp.endOffset();
            double eo = ea.isEmpty() ? rb : -sp.startOffset();
            reversed.add(new PaintSpan(sp.id(), sp.routeId(), sp.channelId(),
                    sa, so, ea, eo, sp.value(), sp.confidence(), sp.falloff(),
                    sp.featherOut(), sp.featherIn(), sp.layer(), sp.label()));
        }
        nextSpans.put(oldRoute.id(), reversed);
        return new PaintData(data.revision() + 1, nextSpans, data.verticalKeysByRoute(),
                data.lockedRoutes(), data.hiddenRoutes(), data.isolatedRoute(),
                data.fallbackWorldY(), data.useWorldFallback(), data.embankment(), data.elevation(),
                data.topologyWarnings(), List.of(new DirtyRange(oldRoute.id(), 0, len)));
    }

    /** Remaps paint when a junction/merge anchor shifts by {@code deltaS} along the route. */
    public static PaintData remapOnMergeRelocation(PaintData data, String routeId, String anchorId, double deltaS) {
        var spans = data.spans(routeId);
        if (spans.isEmpty()) return data;
        // Anchor-relative spans move automatically with their anchor! Only flag spans spanning across it with mixed anchors.
        var warnings = new ArrayList<>(data.topologyWarnings());
        double dirtyMin = Double.MAX_VALUE, dirtyMax = 0.0;
        for (var sp : spans) {
            boolean usesStart = sp.startAnchor().equals(anchorId);
            boolean usesEnd = sp.endAnchor().equals(anchorId);
            if (usesStart || usesEnd) {
                dirtyMin = Math.min(dirtyMin, Math.max(0.0, sp.startOffset() - Math.abs(deltaS)));
                dirtyMax = Math.max(dirtyMax, sp.endOffset() + Math.abs(deltaS) + 16.0);
            }
        }
        List<DirtyRange> dirty = dirtyMin <= dirtyMax ? List.of(new DirtyRange(routeId, dirtyMin, dirtyMax)) : List.of();
        return new PaintData(data.revision() + 1, data.spansByRoute(), data.verticalKeysByRoute(),
                data.lockedRoutes(), data.hiddenRoutes(), data.isolatedRoute(),
                data.fallbackWorldY(), data.useWorldFallback(), data.embankment(), data.elevation(),
                warnings, dirty);
    }

    /** Lane widening keeps longitudinal anchor-relative paint intact and marks the route dirty for width rebuild. */
    public static PaintData remapOnWidening(PaintData data, String routeId) {
        return new PaintData(data.revision() + 1, data.spansByRoute(), data.verticalKeysByRoute(),
                data.lockedRoutes(), data.hiddenRoutes(), data.isolatedRoute(),
                data.fallbackWorldY(), data.useWorldFallback(), data.embankment(), data.elevation(),
                data.topologyWarnings(), List.of(new DirtyRange(routeId, 0, Double.MAX_VALUE)));
    }

    // ------------------------------------------------------------------ JSON serialization

    private static final Gson GSON = new Gson();

    public static JsonObject toJson(PaintData data) {
        var root = new JsonObject();
        root.addProperty("version", 1);
        root.addProperty("revision", data.revision());
        if (data.isolatedRoute() != null) root.addProperty("isolatedRoute", data.isolatedRoute());
        if (data.fallbackWorldY() != null) root.addProperty("fallbackWorldY", data.fallbackWorldY());
        root.addProperty("useWorldFallback", data.useWorldFallback());
        root.add("embankment", GSON.toJsonTree(data.embankment()));
        root.add("elevation", GSON.toJsonTree(data.elevation()));

        var locked = new JsonArray();
        for (var r : data.lockedRoutes()) locked.add(r);
        root.add("lockedRoutes", locked);

        var hidden = new JsonArray();
        for (var r : data.hiddenRoutes()) hidden.add(r);
        root.add("hiddenRoutes", hidden);

        var spansObj = new JsonObject();
        for (var e : data.spansByRoute().entrySet()) {
            spansObj.add(e.getKey(), GSON.toJsonTree(e.getValue()));
        }
        root.add("spans", spansObj);

        var keysObj = new JsonObject();
        for (var e : data.verticalKeysByRoute().entrySet()) {
            keysObj.add(e.getKey(), GSON.toJsonTree(e.getValue()));
        }
        root.add("verticalKeys", keysObj);

        if (!data.topologyWarnings().isEmpty()) {
            root.add("topologyWarnings", GSON.toJsonTree(data.topologyWarnings()));
        }
        return root;
    }

    public static PaintData fromJson(JsonElement el) {
        if (el == null || !el.isJsonObject()) return PaintData.EMPTY;
        var root = el.getAsJsonObject();
        long rev = root.has("revision") ? root.get("revision").getAsLong() : 0L;
        String isolated = root.has("isolatedRoute") && !root.get("isolatedRoute").isJsonNull()
                ? root.get("isolatedRoute").getAsString() : null;
        Integer fbWorldY = root.has("fallbackWorldY") && !root.get("fallbackWorldY").isJsonNull()
                ? root.get("fallbackWorldY").getAsInt() : null;
        boolean useWorldFb = root.has("useWorldFallback") && root.get("useWorldFallback").getAsBoolean();
        var emb = root.has("embankment") && root.get("embankment").isJsonObject()
                ? GSON.fromJson(root.get("embankment"), AlignmentData.EmbankmentSettings.class)
                : new AlignmentData.EmbankmentSettings();
        var elev = root.has("elevation") && root.get("elevation").isJsonObject()
                ? GSON.fromJson(root.get("elevation"), ElevationConfig.class)
                : new ElevationConfig();

        var locked = new LinkedHashSet<String>();
        if (root.has("lockedRoutes") && root.get("lockedRoutes").isJsonArray()) {
            for (var item : root.getAsJsonArray("lockedRoutes")) locked.add(item.getAsString());
        }
        var hidden = new LinkedHashSet<String>();
        if (root.has("hiddenRoutes") && root.get("hiddenRoutes").isJsonArray()) {
            for (var item : root.getAsJsonArray("hiddenRoutes")) hidden.add(item.getAsString());
        }

        var spansMap = new LinkedHashMap<String, List<PaintSpan>>();
        if (root.has("spans") && root.get("spans").isJsonObject()) {
            for (var e : root.getAsJsonObject("spans").entrySet()) {
                if (!e.getValue().isJsonArray()) continue;
                var list = new ArrayList<PaintSpan>();
                for (var item : e.getValue().getAsJsonArray()) {
                    var sp = GSON.fromJson(item, PaintSpan.class);
                    if (sp != null) list.add(sp);
                }
                if (!list.isEmpty()) spansMap.put(e.getKey(), list);
            }
        }

        var keysMap = new LinkedHashMap<String, List<VerticalKey>>();
        if (root.has("verticalKeys") && root.get("verticalKeys").isJsonObject()) {
            for (var e : root.getAsJsonObject("verticalKeys").entrySet()) {
                if (!e.getValue().isJsonArray()) continue;
                var list = new ArrayList<VerticalKey>();
                for (var item : e.getValue().getAsJsonArray()) {
                    var k = GSON.fromJson(item, VerticalKey.class);
                    if (k != null) list.add(k);
                }
                if (!list.isEmpty()) keysMap.put(e.getKey(), list);
            }
        }

        var warnings = new ArrayList<TopologyWarning>();
        if (root.has("topologyWarnings") && root.get("topologyWarnings").isJsonArray()) {
            for (var item : root.getAsJsonArray("topologyWarnings")) {
                var w = GSON.fromJson(item, TopologyWarning.class);
                if (w != null) warnings.add(w);
            }
        }

        return new PaintData(rev, spansMap, keysMap, locked, hidden, isolated,
                fbWorldY, useWorldFb, emb, elev, warnings, List.of());
    }

    /** Convenience helper to extract {@link PaintData} from an overrides map. */
    public static PaintData fromOverrides(Map<String, JsonElement> overrides) {
        if (overrides == null) return PaintData.EMPTY;
        return fromJson(overrides.get(OVERRIDE_KEY));
    }
}
