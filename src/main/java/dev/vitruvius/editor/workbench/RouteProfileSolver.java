package dev.vitruvius.editor.workbench;

import java.util.*;
import static dev.vitruvius.editor.workbench.AlignmentData.*;
import static dev.vitruvius.editor.workbench.RouteModel.*;

/**
 * Single-pass deterministic station resolver shared by geometry, lighting, material groups,
 * support placement, Heavymatic DIG/CLEAR regions, previews, and exports.
 *
 * <p>Precedence (highest to lowest):
 * <ol>
 *   <li>Explicit painted {@link PaintSpan} on the route/channel (ordered by layer, then insertion order)</li>
 *   <li>Legacy {@link SegmentOverride} baseline (retained for backward compatibility)</li>
 *   <li>Automatic terrain classification (measured solid ground, water surface, or separate fallback datum)</li>
 * </ol>
 */
public final class RouteProfileSolver {
    private RouteProfileSolver() {}

    /** Where a station's resolved construction mode originated. */
    public enum DecisionSource { AUTO_TERRAIN, AUTO_FALLBACK, LEGACY_OVERRIDE, PAINT, UNRESOLVED }

    /** Terrain measurement source at a station. */
    public enum TerrainSource { LOADED_SOLID, LOADED_WATER, FALLBACK_WORLD, FALLBACK_LOCAL, UNKNOWN }

    /** Actionable diagnostic attached to an interval along a route. */
    public record ProfileDiagnostic(
            String id,
            String routeId,
            int startStation,
            int endStation,
            Diagnostic.Severity severity,
            String message,
            String remedy,
            boolean blocks
    ) {}

    /** Resolved engineering state for a single integer station along a route. */
    public record ResolvedStation(
            int index,
            int x,
            int z,
            int localDeckY,
            int worldDeckY,
            boolean halfBlock,
            int dx,
            int dz,
            SegmentMode autoMode,
            SegmentMode overrideMode,
            SegmentMode resolvedMode,
            DecisionSource source,
            Transition transition,
            TerrainSource terrainSource,
            Integer solidY,
            Integer surfaceY,
            Integer waterY,
            Integer cover,
            Integer freeboard,
            Integer embankmentBaseY,
            boolean embankmentUnresolved,
            Map<String, Double> channels
    ) {}

    /** Complete resolved result for a single route. */
    public record ResolvedRoute(
            RouteDef route,
            List<ResolvedStation> stations,
            List<Zone> zones,
            List<ProfileDiagnostic> diagnostics
    ) {
        public boolean hasBlocking() {
            return diagnostics.stream().anyMatch(ProfileDiagnostic::blocks);
        }

        public ResolvedStation at(int index) {
            if (stations.isEmpty()) return null;
            return stations.get(Math.clamp(index, 0, stations.size() - 1));
        }

        public ResolvedStation atDistance(double s) {
            return at((int) Math.round(s));
        }
    }

    /**
     * Evaluates a typed numeric/scalar/mask channel at distance {@code s} along {@code route}.
     * Deterministic blending: REPLACE uses last layer; ADD sums weighted values; MAX/MIN fold;
     * CONFIDENCE picks the highest-confidence span (last span breaks ties).
     */
    public static double sampleChannel(
            RouteDef route,
            ChannelSpec spec,
            PaintData paint,
            double s,
            double fallbackDefault
    ) {
        if (paint == null) return spec != null ? spec.defaultValue() : fallbackDefault;
        var spans = paint.spans(route.id(), spec != null ? spec.id() : "");
        if (spans.isEmpty()) return spec != null ? spec.defaultValue() : fallbackDefault;
        return sampleChannelSpans(route, spec, spans, s, spec != null ? spec.defaultValue() : fallbackDefault);
    }

    public static double sampleChannelSpans(
            RouteDef route,
            ChannelSpec spec,
            List<PaintSpan> spans,
            double s,
            double base
    ) {
        if (spans == null || spans.isEmpty()) return base;
        var sorted = new ArrayList<>(spans);
        sorted.sort(Comparator.comparingInt(PaintSpan::layer));
        BlendRule blend = spec != null ? spec.blend() : BlendRule.REPLACE;
        double acc = base;
        double bestConf = -1.0;
        double bestVal = base;
        boolean hit = false;
        for (var sp : sorted) {
            double lo = route.resolveDistance(sp.startAnchor(), sp.startOffset());
            double hi = route.resolveDistance(sp.endAnchor(), sp.endOffset());
            double w = sp.weightAt(s, lo, hi);
            if (w <= 0.0) continue;
            hit = true;
            switch (blend) {
                case REPLACE, SMOOTH -> acc = acc * (1.0 - w) + sp.value() * w;
                case ADD -> acc += sp.value() * w;
                case MAX -> acc = Math.max(acc, sp.value());
                case MIN -> acc = Math.min(acc, sp.value());
                case CONFIDENCE -> {
                    if (w >= bestConf) {
                        bestConf = w;
                        bestVal = sp.value();
                    }
                }
            }
        }
        double result = blend == BlendRule.CONFIDENCE ? (hit ? bestVal : base) : acc;
        return spec != null ? spec.clamp(result) : result;
    }

    /**
     * Resolves an entire route once from terrain, fallback datum, legacy overrides, typed paint spans,
     * vertical keys, and thresholds.
     */
    public static ResolvedRoute resolve(
            RouteDef route,
            TerrainProfile terrain,
            int instanceWorldY,
            int legacyLocalFallbackY,
            Thresholds thresholds,
            PaintData paint,
            List<SegmentOverride> legacyOverrides,
            List<ChannelSpec> channelSpecs,
            int defaultDeckY,
            boolean allowLegacyTrenchAsRetained
    ) {
        thresholds = thresholds == null ? new Thresholds() : thresholds;
        paint = paint == null ? PaintData.EMPTY : paint;
        legacyOverrides = legacyOverrides == null ? List.of() : legacyOverrides;
        var diagnostics = new ArrayList<ProfileDiagnostic>();

        String threshErr = thresholds.validationError();
        if (threshErr != null) {
            diagnostics.add(new ProfileDiagnostic(
                    "invalid_thresholds", route.id(), 0, Math.max(0, (int) Math.round(route.length())),
                    Diagnostic.Severity.ERROR, threshErr,
                    "Ensure Trench <= Cut-and-Cover (Tunnel_Depth) <= Deep Tunnel (Deep_Tunnel_Depth) and Fill <= Bridge",
                    true
            ));
        }

        if (terrain != null && terrain.isStale(new dev.vitruvius.editor.core.Vec3i(0, instanceWorldY, 0))
                && terrain.worldOrigin() != null && terrain.worldOrigin().y() != instanceWorldY) {
            diagnostics.add(new ProfileDiagnostic(
                    "terrain_stale", route.id(), 0, Math.max(0, (int) Math.round(route.length())),
                    Diagnostic.Severity.WARNING,
                    "Terrain snapshot sampled at world Y" + terrain.worldOrigin().y() + " but instance is now at Y" + instanceWorldY,
                    "Click Recapture Terrain or enable World Fallback Surface Y",
                    false
            ));
        }

        // Resolve local fallback Y without mutating legacy local settings when world fallback is off.
        int effectiveLocalFallbackY;
        boolean usingWorldFallback;
        if (paint.useWorldFallback() && paint.fallbackWorldY() != null) {
            effectiveLocalFallbackY = TerrainProfile.worldToLocalY(paint.fallbackWorldY(), instanceWorldY);
            usingWorldFallback = true;
        } else if (terrain != null && terrain.fallbackWorldY() != null) {
            effectiveLocalFallbackY = terrain.resolveLocalFallbackY(legacyLocalFallbackY, instanceWorldY);
            usingWorldFallback = true;
        } else {
            effectiveLocalFallbackY = legacyLocalFallbackY;
            usingWorldFallback = false;
        }

        int len = Math.max(1, (int) Math.round(route.length()) + 1);
        var modeSpans = paint.spans(route.id(), CHANNEL_STRUCTURE_MODE);
        var gradeOffsetSpans = paint.spans(route.id(), CHANNEL_GRADE_OFFSET);
        var embDepthSpans = paint.spans(route.id(), CHANNEL_EMBANKMENT_DEPTH);
        var embSlopeSpans = paint.spans(route.id(), CHANNEL_EMBANKMENT_SLOPE);

        var verticalKeys = new ArrayList<>(paint.verticalKeys(route.id()));
        verticalKeys.sort(Comparator.comparingDouble(k -> route.resolveDistance(k.anchorId(), k.offset())));

        var modeChannel = findChannel(channelSpecs, CHANNEL_STRUCTURE_MODE);
        var raw = new ArrayList<ResolvedStation>(len);
        int maxRun = Math.max(1, paint.elevation().maxGradeRun());
        int prevDeckY = defaultDeckY;

        for (int i = 0; i < len; i++) {
            double s = Math.min(i, route.length());
            Vec3d pos = route.positionAt(s);
            Vec3d nextPos = route.positionAt(Math.min(route.length(), s + 1.0));
            int dx = Integer.compare((int) Math.round(nextPos.x()), (int) Math.round(pos.x()));
            int dz = Integer.compare((int) Math.round(nextPos.z()), (int) Math.round(pos.z()));
            int x = (int) Math.round(pos.x());
            int z = (int) Math.round(pos.z());

            double baseDeckY = verticalKeys.isEmpty() ? pos.y() : interpolateVertical(route, verticalKeys, s, pos.y());
            double gradeOff = gradeOffsetSpans.isEmpty() ? 0.0
                    : sampleChannelSpans(route, findChannel(channelSpecs, CHANNEL_GRADE_OFFSET), gradeOffsetSpans, s, 0.0);
            double continuousY = baseDeckY + gradeOff;

            // Legacy override baseline (for deckYOffset and mode)
            SegmentOverride legacy = null;
            for (var o : legacyOverrides) {
                if (i >= o.start() && i <= o.end()) legacy = o;
            }
            if (legacy != null) continuousY += legacy.deckYOffset();

            int deckY = (int) Math.floor(continuousY + 1e-8);
            boolean half = Math.abs(continuousY - deckY) >= 0.5;
            if (i > 0 && Math.abs(deckY - prevDeckY) > 1 && verticalKeys.isEmpty() && gradeOffsetSpans.isEmpty()) {
                // Only flag step jumps from explicit profile edits (vertical keys / paint handled below).
            }

            // Terrain measurement (strictly never treat unloaded as zero!)
            TerrainProfile.Column col = terrain == null ? TerrainProfile.UNKNOWN : terrain.at(x, z);
            TerrainSource tSrc;
            Integer solidY = null, surfaceY = null, waterY = null, cover = null, freeboard = null;
            SegmentMode autoMode;
            if (col.loaded()) {
                if (col.solidY() != TerrainProfile.NONE) solidY = col.solidY();
                if (col.surfaceY() != TerrainProfile.NONE) surfaceY = col.surfaceY();
                if (col.waterY() != TerrainProfile.NONE) waterY = col.waterY();
                if (waterY != null) {
                    tSrc = TerrainSource.LOADED_WATER;
                    freeboard = deckY - waterY;
                    if (solidY != null) cover = solidY - deckY;
                    autoMode = SegmentMode.BRIDGE;
                } else if (solidY != null) {
                    tSrc = TerrainSource.LOADED_SOLID;
                    cover = solidY - deckY;
                    autoMode = classifyCover(cover, thresholds, allowLegacyTrenchAsRetained);
                } else {
                    tSrc = TerrainSource.UNKNOWN;
                    autoMode = SegmentMode.AT_GRADE;
                }
            } else {
                tSrc = usingWorldFallback ? TerrainSource.FALLBACK_WORLD : TerrainSource.FALLBACK_LOCAL;
                cover = effectiveLocalFallbackY - deckY;
                autoMode = classifyCover(cover, thresholds, allowLegacyTrenchAsRetained);
            }

            // Legacy override mode
            SegmentMode overrideMode = null;
            if (legacy != null && legacy.mode() != null && legacy.mode() != SegmentMode.AUTO) {
                overrideMode = legacy.mode().migrated(allowLegacyTrenchAsRetained);
            }

            // Explicit paint mode (highest precedence; deterministic confidence resolution)
            SegmentMode paintMode = null;
            if (!modeSpans.isEmpty()) {
                double bestConf = 0.0;
                double bestVal = 0.0;
                for (var sp : modeSpans) {
                    double lo = route.resolveDistance(sp.startAnchor(), sp.startOffset());
                    double hi = route.resolveDistance(sp.endAnchor(), sp.endOffset());
                    double w = sp.weightAt(s, lo, hi);
                    if (w >= 0.5 && w >= bestConf) {
                        bestConf = w;
                        bestVal = sp.value();
                    }
                }
                if (bestConf >= 0.5) {
                    paintMode = decodeMode(bestVal, modeChannel).migrated(allowLegacyTrenchAsRetained);
                }
            }

            SegmentMode resolved;
            DecisionSource src;
            if (paintMode != null && paintMode != SegmentMode.AUTO) {
                resolved = paintMode;
                src = DecisionSource.PAINT;
            } else if (overrideMode != null) {
                resolved = overrideMode;
                src = DecisionSource.LEGACY_OVERRIDE;
            } else {
                resolved = autoMode;
                src = col.loaded() ? DecisionSource.AUTO_TERRAIN : DecisionSource.AUTO_FALLBACK;
            }

            // Embankment base resolution (preserves deck elevation!)
            Integer embBaseY = null;
            boolean embUnresolved = false;
            if (resolved == SegmentMode.EMBANKMENT) {
                var emb = paint.embankment();
                double paintedDepth = embDepthSpans.isEmpty() ? 0.0
                        : sampleChannelSpans(route, findChannel(channelSpecs, CHANNEL_EMBANKMENT_DEPTH), embDepthSpans, s, 0.0);
                int targetBase;
                switch (emb.baseMode()) {
                    case SOLID_TERRAIN_LAKEBED -> {
                        if (col.loaded() && solidY != null) {
                            targetBase = solidY - emb.embedDepth() - emb.extraDownward() - (int) Math.round(paintedDepth);
                        } else {
                            // Missing bed data -> mark unresolved instead of silently filling lakes or floating toes!
                            embUnresolved = true;
                            targetBase = deckY - Math.min(emb.maxDepth(), Math.max(1, emb.relativeDepth()));
                        }
                    }
                    case FIXED_WORLD_Y -> {
                        int localFixed = TerrainProfile.worldToLocalY(emb.fixedWorldY(), instanceWorldY);
                        targetBase = localFixed - emb.extraDownward() - (int) Math.round(paintedDepth);
                    }
                    case RELATIVE_DEPTH -> {
                        targetBase = deckY - emb.relativeDepth() - emb.extraDownward() - (int) Math.round(paintedDepth);
                    }
                    default -> targetBase = deckY - 1;
                }
                int maxReach = deckY - emb.maxDepth();
                if (targetBase < maxReach) {
                    embUnresolved = true;
                    targetBase = maxReach;
                }
                embBaseY = Math.min(deckY - 1, targetBase);
            }

            // Populate all custom declared channels for downstream HDA consumption
            Map<String, Double> chVals = Collections.emptyMap();
            if (channelSpecs != null && !channelSpecs.isEmpty()) {
                chVals = new LinkedHashMap<>();
                for (var spec : channelSpecs) {
                    if (!spec.appliesTo(route.id())) continue;
                    chVals.put(spec.id(), sampleChannel(route, spec, paint, s, spec.defaultValue()));
                }
            } else if (!embSlopeSpans.isEmpty()) {
                chVals = Map.of(CHANNEL_EMBANKMENT_SLOPE,
                        sampleChannelSpans(route, null, embSlopeSpans, s, paint.embankment().sideSlope()));
            }

            raw.add(new ResolvedStation(
                    i, x, z, deckY, instanceWorldY + deckY, half, dx, dz,
                    autoMode, overrideMode, resolved, src, Transition.NONE,
                    tSrc, solidY, surfaceY, waterY, cover, freeboard,
                    embBaseY, embUnresolved, chVals
            ));
            prevDeckY = deckY;
        }

        // Minimum run-length filter on purely automatic stations (never overrides paint/manual or BRIDGE)
        int minRun = thresholds.minRunLength();
        for (int i = 0; i < raw.size(); ) {
            var a = raw.get(i);
            int k = i + 1;
            while (k < raw.size() && raw.get(k).resolvedMode == a.resolvedMode
                    && raw.get(k).source == a.source && isAuto(a.source)) k++;
            if (isAuto(a.source) && a.resolvedMode != SegmentMode.BRIDGE && k - i < minRun && (i > 0 || k < raw.size())) {
                var neighbor = raw.get(i > 0 ? i - 1 : k).resolvedMode;
                for (int p = i; p < k; p++) {
                    var r = raw.get(p);
                    raw.set(p, withModeAndTransition(r, neighbor, Transition.NONE));
                }
            }
            i = k;
        }

        // Assign real transitions strictly at actual mode boundaries + collect actionable diagnostics
        var out = new ArrayList<ResolvedStation>(raw.size());
        SegmentMode prevMode = SegmentMode.AT_GRADE;
        for (int i = 0; i < raw.size(); i++) {
            var r = raw.get(i);
            Transition tr = i == 0 ? Transition.NONE : transitionBetween(prevMode, r.resolvedMode);
            out.add(withModeAndTransition(r, r.resolvedMode, tr));
            prevMode = r.resolvedMode;
        }

        // Diagnostics: exposed tunnel roofs, buried traffic, unresolved embankments, impossible grades
        collectIntervalDiagnostics(route, out, thresholds, maxRun, diagnostics);
        return new ResolvedRoute(route, List.copyOf(out), zonesOf(out), List.copyOf(diagnostics));
    }

    /**
     * Solves vertical Y profile for a motorway axis from central {@link ElevationConfig} controls.
     * Supports crossing height, independent per-end heights/holds/descents, grade transitions, and legacy mode.
     */
    public static int solveAxisDeckY(
            ElevationConfig cfg,
            boolean isUpper,
            double absDistFromCenter,
            double totalHalfLength,
            double sign
    ) {
        if (cfg == null || cfg.useLegacyProfile()) {
            if (!isUpper) return 0;
            return Math.max(0, 10 - Math.max(0, (int) Math.floor(absDistFromCenter) - 96) * 10 / 62);
        }
        int baseY = isUpper ? cfg.upperCrossingY() : cfg.lowerBaseY();
        int endY = isUpper
                ? (sign < 0 ? cfg.upperStartEndY() : cfg.upperFinishEndY())
                : (sign < 0 ? cfg.lowerStartEndY() : cfg.lowerFinishEndY());
        int hold = isUpper
                ? (sign < 0 ? cfg.upperHoldStart() : cfg.upperHoldFinish())
                : (sign < 0 ? cfg.lowerHoldStart() : cfg.lowerHoldFinish());
        if (absDistFromCenter <= hold || baseY == endY) return baseY;
        double run = Math.max(1.0, totalHalfLength - hold);
        double t = Math.clamp((absDistFromCenter - hold) / run, 0.0, 1.0);
        // Smooth grade transition if requested
        if (cfg.gradeTransitionLength() > 0 && run > 0) {
            double frac = Math.min(0.45, cfg.gradeTransitionLength() / run);
            if (t < frac) t = (t * t) / (2.0 * frac * (1.0 - frac));
            else if (t > 1.0 - frac) {
                double u = 1.0 - t;
                t = 1.0 - (u * u) / (2.0 * frac * (1.0 - frac));
            } else {
                t = (t - frac * 0.5) / (1.0 - frac);
            }
        }
        double y = baseY + (endY - baseY) * Math.clamp(t, 0.0, 1.0);
        return (int) Math.round(y);
    }

    /** Checks whether an elevation profile satisfies max grade and returns a diagnostic if impossible. */
    public static ProfileDiagnostic validateGrade(
            String routeId,
            int startStation,
            int endStation,
            int startY,
            int endY,
            int maxGradeRun
    ) {
        int len = Math.abs(endStation - startStation);
        int rise = Math.abs(endY - startY);
        if (rise == 0) return null;
        if (len == 0 || rise * maxGradeRun > len) {
            int needed = rise * maxGradeRun;
            return new ProfileDiagnostic(
                    "impossible_grade", routeId,
                    Math.min(startStation, endStation), Math.max(startStation, endStation),
                    Diagnostic.Severity.ERROR,
                    "Grade exceeds 1:" + maxGradeRun + " (" + rise + " blocks over " + len + " blocks)",
                    "Increase ramp/approach length to at least " + needed + " blocks, reduce descent, or relax Max Grade",
                    true
            );
        }
        return null;
    }

    private static void collectIntervalDiagnostics(
            RouteDef route,
            List<ResolvedStation> stations,
            Thresholds t,
            int maxGradeRun,
            List<ProfileDiagnostic> out
    ) {
        // Group contiguous warnings to keep diagnostics clean and readable
        int exposedStart = -1, buriedStart = -1, unresEmbStart = -1;
        for (int i = 0; i <= stations.size(); i++) {
            ResolvedStation st = i < stations.size() ? stations.get(i) : null;
            boolean exposed = st != null && st.resolvedMode.isTunnel() && st.cover != null && st.cover < 6;
            boolean buried = st != null && !st.resolvedMode.isTunnel() && st.cover != null && st.cover >= t.low();
            boolean unresEmb = st != null && st.embankmentUnresolved;

            if (exposed && exposedStart < 0) exposedStart = i;
            else if (!exposed && exposedStart >= 0) {
                out.add(new ProfileDiagnostic("exposed_roof", route.id(), exposedStart, i - 1,
                        Diagnostic.Severity.WARNING,
                        "Tunnel roof may be exposed (cover < 6 blocks)",
                        "Paint Open Cutting / Retained Trench / At Grade, or lower the road deck",
                        false));
                exposedStart = -1;
            }
            if (buried && buriedStart < 0) buriedStart = i;
            else if (!buried && buriedStart >= 0) {
                out.add(new ProfileDiagnostic("buried_traffic", route.id(), buriedStart, i - 1,
                        Diagnostic.Severity.WARNING,
                        "Non-tunnel mode requested beneath deep cover (>= " + t.low() + " blocks)",
                        "Paint Cut-and-Cover / Deep Tunnel / Retained Trench, or verify fallback surface Y",
                        false));
                buriedStart = -1;
            }
            if (unresEmb && unresEmbStart < 0) unresEmbStart = i;
            else if (!unresEmb && unresEmbStart >= 0) {
                out.add(new ProfileDiagnostic("embankment_unresolved", route.id(), unresEmbStart, i - 1,
                        Diagnostic.Severity.WARNING,
                        "Embankment base missing solid bed data or exceeded max depth limit",
                        "Recapture terrain over lakebed, switch to Bridge mode, or set an explicit Fixed World Y base",
                        false));
                unresEmbStart = -1;
            }
        }
        // Check steep grade jumps between adjacent stations
        for (int i = 1; i < stations.size(); i++) {
            int dy = Math.abs(stations.get(i).localDeckY - stations.get(i - 1).localDeckY);
            if (dy > 1) {
                out.add(new ProfileDiagnostic("sudden_step", route.id(), i - 1, i,
                        Diagnostic.Severity.ERROR,
                        "Sudden vertical step of " + dy + " blocks between stations " + (i - 1) + " and " + i,
                        "Smooth vertical keys or lengthen transition (max 1:" + maxGradeRun + ")",
                        true));
            }
        }
    }

    private static double interpolateVertical(RouteDef route, List<VerticalKey> keys, double s, double fallbackY) {
        if (keys.isEmpty()) return fallbackY;
        if (keys.size() == 1) return keys.getFirst().deckY();
        double s0 = route.resolveDistance(keys.getFirst().anchorId(), keys.getFirst().offset());
        if (s <= s0) return keys.getFirst().deckY();
        for (int i = 1; i < keys.size(); i++) {
            double sa = route.resolveDistance(keys.get(i - 1).anchorId(), keys.get(i - 1).offset());
            double sb = route.resolveDistance(keys.get(i).anchorId(), keys.get(i).offset());
            if (s <= sb) {
                double t = Math.abs(sb - sa) < 1e-9 ? 0.0 : (s - sa) / (sb - sa);
                return keys.get(i - 1).deckY() + (keys.get(i).deckY() - keys.get(i - 1).deckY()) * t;
            }
        }
        return keys.getLast().deckY();
    }

    private static SegmentMode classifyCover(int cover, Thresholds t, boolean trenchAsRetained) {
        if (cover >= t.deep()) return SegmentMode.DEEP_TUNNEL;
        if (cover >= t.low()) return SegmentMode.LOW_TUNNEL;
        if (cover >= t.trench()) return trenchAsRetained ? SegmentMode.RETAINED_TRENCH : SegmentMode.OPEN_CUTTING;
        if (-cover >= t.bridge()) return SegmentMode.BRIDGE;
        if (-cover >= t.fill()) return SegmentMode.EMBANKMENT;
        return SegmentMode.AT_GRADE;
    }

    private static SegmentMode decodeMode(double v, ChannelSpec modeChannel) {
        if (modeChannel != null && !modeChannel.enumValues().isEmpty()) {
            String name = modeChannel.enumLabel(v).strip().toUpperCase(Locale.ROOT)
                    .replace('-', '_').replace(' ', '_');
            return switch (name) {
                case "AUTO" -> SegmentMode.AUTO;
                case "AT_GRADE", "GRADE" -> SegmentMode.AT_GRADE;
                case "EMBANKMENT", "DAM", "EMBANKMENT_(DAM)" -> SegmentMode.EMBANKMENT;
                case "BRIDGE" -> SegmentMode.BRIDGE;
                case "OPEN_CUTTING", "CUTTING" -> SegmentMode.OPEN_CUTTING;
                case "RETAINED_TRENCH" -> SegmentMode.RETAINED_TRENCH;
                case "TRENCH" -> SegmentMode.TRENCH;
                case "CUT_AND_COVER", "LOW_TUNNEL", "SHALLOW_TUNNEL" -> SegmentMode.LOW_TUNNEL;
                case "DEEP_TUNNEL", "DEEP" -> SegmentMode.DEEP_TUNNEL;
                default -> SegmentMode.AUTO;
            };
        }
        int idx = Math.clamp((int) Math.rint(v), 0, SegmentMode.values().length - 1);
        return SegmentMode.values()[idx];
    }

    private static boolean isAuto(DecisionSource s) {
        return s == DecisionSource.AUTO_TERRAIN || s == DecisionSource.AUTO_FALLBACK;
    }

    private static ChannelSpec findChannel(List<ChannelSpec> specs, String id) {
        if (specs == null) return null;
        for (var s : specs) if (s.id().equals(id)) return s;
        return null;
    }

    private static ResolvedStation withModeAndTransition(ResolvedStation r, SegmentMode mode, Transition tr) {
        return new ResolvedStation(r.index, r.x, r.z, r.localDeckY, r.worldDeckY, r.halfBlock,
                r.dx, r.dz, r.autoMode, r.overrideMode, mode, r.source, tr,
                r.terrainSource, r.solidY, r.surfaceY, r.waterY, r.cover, r.freeboard,
                r.embankmentBaseY, r.embankmentUnresolved, r.channels);
    }

    private static List<Zone> zonesOf(List<ResolvedStation> stations) {
        var zones = new ArrayList<Zone>();
        SegmentMode prev = SegmentMode.AT_GRADE;
        for (int i = 0; i < stations.size(); ) {
            var s = stations.get(i);
            int k = i + 1;
            while (k < stations.size() && stations.get(k).resolvedMode == s.resolvedMode) k++;
            Transition tr = i == 0 ? Transition.NONE : transitionBetween(prev, s.resolvedMode);
            zones.add(new Zone(s.index, stations.get(k - 1).index, s.resolvedMode, tr));
            prev = s.resolvedMode;
            i = k;
        }
        return zones;
    }
}
