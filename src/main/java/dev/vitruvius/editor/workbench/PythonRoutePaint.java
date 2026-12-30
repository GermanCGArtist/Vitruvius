package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.workbench.PyScript.Builtin;
import dev.vitruvius.editor.workbench.PyScript.Tuple;
import dev.vitruvius.editor.workbench.RouteModel.*;
import static dev.vitruvius.editor.workbench.RouteModel.*;
import java.util.*;

/**
 * Sandboxed Python interface ({@code routes}) exposing typed paint channels, routes,
 * fallback world-space datum resolution, elevation profile settings, and embankment base rules.
 * Asset-agnostic: HDAs declare their own routes and channels dynamically into {@link Annotations}.
 */
final class PythonRoutePaint implements PyScript.PyObject {
    private final PaintData paint;
    private final int instanceWorldY;
    private final Annotations notes;
    private final Map<String, ChannelSpec> declaredChannels = new LinkedHashMap<>();

    PythonRoutePaint(PaintData paint, int instanceWorldY, Annotations notes) {
        this.paint = paint == null ? PaintData.EMPTY : paint;
        this.instanceWorldY = instanceWorldY;
        this.notes = notes;
    }

    @Override
    public String typeName() {
        return "routes";
    }

    @Override
    public Object attribute(String name) {
        return switch (name) {
            case "has_paint" -> !paint.isEmpty();
            case "revision" -> paint.revision();
            case "use_world_fallback" -> paint.useWorldFallback() && paint.fallbackWorldY() != null;
            case "world_origin_y" -> (long) instanceWorldY;
            case "fallback_world_y" -> paint.fallbackWorldY() == null ? null : (long) paint.fallbackWorldY();
            case "fallback_y" -> (Builtin) (a, k) -> {
                int localDefault = a.isEmpty() ? 0 : (int) Math.round(PyScript.num(a.getFirst()));
                return (long) paint.resolveFallbackLocalY(localDefault, instanceWorldY);
            };
            case "declare_channel" -> (Builtin) (a, k) -> {
                String id = str(a, k, 0, "id", "");
                if (id.isEmpty()) throw new IllegalArgumentException("declare_channel needs id");
                String label = str(a, k, 1, "name", id);
                String kindStr = str(a, k, 2, "kind", "SCALAR").toUpperCase(Locale.ROOT);
                ChannelKind kind = switch (kindStr) {
                    case "NUMERIC_TARGET", "TARGET", "NUMERIC" -> ChannelKind.NUMERIC_TARGET;
                    case "MASK", "BOOL" -> ChannelKind.MASK;
                    case "ENUM", "MODE", "CHOICE" -> ChannelKind.ENUM;
                    default -> ChannelKind.SCALAR;
                };
                String units = str(a, k, -1, "units", "");
                double min = num(a, k, -1, "min", 0.0);
                double max = num(a, k, -1, "max", 1.0);
                double def = num(a, k, -1, "default", 0.0);
                List<String> values = strList(k.get("values"));
                String blendStr = str(a, k, -1, "blend", kind == ChannelKind.ENUM ? "CONFIDENCE" : "REPLACE").toUpperCase(Locale.ROOT);
                BlendRule blend;
                try { blend = BlendRule.valueOf(blendStr); }
                catch (IllegalArgumentException ex) { blend = BlendRule.REPLACE; }
                Set<String> routes = new LinkedHashSet<>(strList(k.get("routes")));
                var spec = new ChannelSpec(id, label, units, kind, min, max, def, values, blend, routes);
                declaredChannels.put(id, spec);
                if (notes != null) notes.addChannel(spec);
                return null;
            };
            case "declare_route" -> (Builtin) (a, k) -> {
                String id = str(a, k, 0, "id", "");
                if (id.isEmpty()) throw new IllegalArgumentException("declare_route needs id");
                String label = str(a, k, 1, "label", id);
                String group = str(a, k, -1, "group", "");
                String paired = str(a, k, -1, "paired", "");
                double length = num(a, k, -1, "length", 0.0);
                var poly = new ArrayList<Vec3d>();
                if (k.get("points") instanceof List<?> pts) {
                    for (Object p : pts) {
                        if (p instanceof List<?> c && c.size() >= 3) {
                            poly.add(new Vec3d(PyScript.num(c.get(0)), PyScript.num(c.get(1)), PyScript.num(c.get(2))));
                        } else if (p instanceof Tuple t && t.items().size() >= 3) {
                            poly.add(new Vec3d(PyScript.num(t.items().get(0)), PyScript.num(t.items().get(1)), PyScript.num(t.items().get(2))));
                        }
                    }
                }
                var anchors = new ArrayList<Anchor>();
                if (k.get("anchors") instanceof List<?> ans) {
                    for (Object an : ans) {
                        List<?> items = an instanceof List<?> l ? l : an instanceof Tuple t ? t.items() : null;
                        if (items != null && items.size() >= 2) {
                            String aid = String.valueOf(items.get(0));
                            double s = PyScript.num(items.get(1));
                            String ak = items.size() >= 3 ? String.valueOf(items.get(2)) : "control";
                            anchors.add(new Anchor(aid, s, Vec3d.ZERO, ak));
                        }
                    }
                }
                if (notes != null) notes.addRoute(new RouteDef(id, label, group, paired, length, anchors, poly));
                return null;
            };
            case "value" -> (Builtin) (a, k) -> {
                String routeId = str(a, k, 0, "route", "");
                String channelId = str(a, k, 1, "channel", "");
                double s = num(a, k, 2, "s", 0.0);
                double def = num(a, k, 3, "default", 0.0);
                var spans = paint.spans(routeId, channelId);
                if (spans.isEmpty()) return def;
                var spec = declaredChannels.get(channelId);
                // Distance-only resolution when no RouteDef length needed
                var route = syntheticRoute(routeId, spans);
                return RouteProfileSolver.sampleChannelSpans(route, spec, spans, s, def);
            };
            case "mode" -> (Builtin) (a, k) -> {
                String routeId = str(a, k, 0, "route", "");
                double s = num(a, k, 1, "s", 0.0);
                String def = str(a, k, 2, "default", "AUTO");
                var spans = paint.spans(routeId, CHANNEL_STRUCTURE_MODE);
                if (spans.isEmpty()) return def;
                var spec = declaredChannels.get(CHANNEL_STRUCTURE_MODE);
                var route = syntheticRoute(routeId, spans);
                double bestConf = 0.0;
                double bestVal = 0.0;
                for (var sp : spans) {
                    double lo = route.resolveDistance(sp.startAnchor(), sp.startOffset());
                    double hi = route.resolveDistance(sp.endAnchor(), sp.endOffset());
                    double w = sp.weightAt(s, lo, hi);
                    if (w >= 0.5 && w >= bestConf) {
                        bestConf = w;
                        bestVal = sp.value();
                    }
                }
                if (bestConf < 0.5) return def;
                if (spec != null && !spec.enumValues().isEmpty()) {
                    return spec.enumLabel(bestVal);
                }
                int idx = Math.clamp((int) Math.rint(bestVal), 0, AlignmentData.SegmentMode.values().length - 1);
                return AlignmentData.SegmentMode.values()[idx].name();
            };
            case "deck_y" -> (Builtin) (a, k) -> {
                String routeId = str(a, k, 0, "route", "");
                double s = num(a, k, 1, "s", 0.0);
                double def = num(a, k, 2, "default", 0.0);
                var keys = paint.verticalKeys(routeId);
                double y = def;
                if (!keys.isEmpty()) {
                    var sorted = new ArrayList<>(keys);
                    sorted.sort(Comparator.comparingDouble(VerticalKey::offset));
                    if (s <= sorted.getFirst().offset()) y = sorted.getFirst().deckY();
                    else if (s >= sorted.getLast().offset()) y = sorted.getLast().deckY();
                    else {
                        for (int i = 1; i < sorted.size(); i++) {
                            double sa = sorted.get(i - 1).offset(), sb = sorted.get(i).offset();
                            if (s <= sb) {
                                double t = Math.abs(sb - sa) < 1e-9 ? 0.0 : (s - sa) / (sb - sa);
                                y = sorted.get(i - 1).deckY() + (sorted.get(i).deckY() - sorted.get(i - 1).deckY()) * t;
                                break;
                            }
                        }
                    }
                }
                var gSpans = paint.spans(routeId, CHANNEL_GRADE_OFFSET);
                if (!gSpans.isEmpty()) {
                    y += RouteProfileSolver.sampleChannelSpans(syntheticRoute(routeId, gSpans), null, gSpans, s, 0.0);
                }
                return y;
            };
            case "embankment_base" -> (Builtin) (a, k) -> {
                String routeId = str(a, k, 0, "route", "");
                double s = num(a, k, 1, "s", 0.0);
                int deckY = (int) Math.round(num(a, k, 2, "deck_y", 0.0));
                Object solidObj = a.size() > 3 ? a.get(3) : k.get("solid_y");
                Integer solidY = solidObj instanceof Number n ? n.intValue() : null;
                var emb = paint.embankment();
                double extra = 0.0;
                var dSpans = paint.spans(routeId, CHANNEL_EMBANKMENT_DEPTH);
                if (!dSpans.isEmpty()) {
                    extra = RouteProfileSolver.sampleChannelSpans(syntheticRoute(routeId, dSpans), null, dSpans, s, 0.0);
                }
                int base;
                boolean unresolved = false;
                switch (emb.baseMode()) {
                    case SOLID_TERRAIN_LAKEBED -> {
                        if (solidY != null) {
                            base = solidY - emb.embedDepth() - emb.extraDownward() - (int) Math.round(extra);
                        } else {
                            unresolved = true;
                            base = deckY - Math.min(emb.maxDepth(), Math.max(1, emb.relativeDepth()));
                        }
                    }
                    case FIXED_WORLD_Y -> base = TerrainProfile.worldToLocalY(emb.fixedWorldY(), instanceWorldY)
                            - emb.extraDownward() - (int) Math.round(extra);
                    case RELATIVE_DEPTH -> base = deckY - emb.relativeDepth() - emb.extraDownward() - (int) Math.round(extra);
                    default -> base = deckY - 1;
                }
                if (base < deckY - emb.maxDepth()) {
                    unresolved = true;
                    base = deckY - emb.maxDepth();
                }
                base = Math.min(deckY - 1, base);
                return Tuple.of((long) base, unresolved);
            };
            case "embankment_slope" -> (Builtin) (a, k) -> {
                String routeId = str(a, k, 0, "route", "");
                double s = num(a, k, 1, "s", 0.0);
                double def = paint.embankment().sideSlope();
                var spans = paint.spans(routeId, CHANNEL_EMBANKMENT_SLOPE);
                if (spans.isEmpty()) return def;
                return RouteProfileSolver.sampleChannelSpans(syntheticRoute(routeId, spans), null, spans, s, def);
            };
            case "elevation_param" -> (Builtin) (a, k) -> {
                String key = str(a, k, 0, "name", "");
                double def = num(a, k, 1, "default", 0.0);
                var e = paint.elevation();
                return switch (key) {
                    case "use_legacy" -> e.useLegacyProfile() ? 1L : 0L;
                    case "datum_world_y" -> (long) e.datumWorldY();
                    case "lower_base_y" -> (long) e.lowerBaseY();
                    case "upper_crossing_y" -> (long) e.upperCrossingY();
                    case "upper_start_end_y" -> (long) e.upperStartEndY();
                    case "upper_finish_end_y" -> (long) e.upperFinishEndY();
                    case "upper_hold_start" -> (long) e.upperHoldStart();
                    case "upper_hold_finish" -> (long) e.upperHoldFinish();
                    case "max_grade_run" -> (long) e.maxGradeRun();
                    case "grade_transition_length" -> (long) e.gradeTransitionLength();
                    case "min_crossing_clearance" -> (long) e.minCrossingClearance();
                    default -> def;
                };
            };
            case "solve_axis_y" -> (Builtin) (a, k) -> {
                boolean isUpper = a.isEmpty() ? false : PyScript.truthy(a.getFirst());
                double dist = num(a, k, 1, "dist", 0.0);
                double halfLen = num(a, k, 2, "half_len", 274.0);
                double sign = num(a, k, 3, "sign", 1.0);
                return (long) RouteProfileSolver.solveAxisDeckY(paint.elevation(), isUpper, dist, halfLen, sign);
            };
            case "is_hidden" -> (Builtin) (a, k) -> paint.isHidden(str(a, k, 0, "route", ""));
            case "is_locked" -> (Builtin) (a, k) -> paint.isLocked(str(a, k, 0, "route", ""));
            case "dirty_ranges" -> {
                var out = new ArrayList<Object>();
                for (var dr : paint.lastDirtyRanges()) {
                    out.add(Tuple.of(dr.routeId(), dr.startS(), dr.endS()));
                }
                yield out;
            }
            default -> throw new IllegalArgumentException("Unknown routes attribute '" + name + "'");
        };
    }

    private static RouteDef syntheticRoute(String routeId, List<PaintSpan> spans) {
        double maxS = 10000.0;
        for (var sp : spans) {
            maxS = Math.max(maxS, Math.max(Math.abs(sp.startOffset()), Math.abs(sp.endOffset())) + 1000.0);
        }
        return new RouteDef(routeId, routeId, "", "", maxS, List.of(), List.of());
    }

    private static String str(List<Object> a, Map<String, Object> k, int idx, String key, String def) {
        if (idx >= 0 && a.size() > idx && a.get(idx) != null) return String.valueOf(a.get(idx));
        Object v = k.get(key);
        return v == null ? def : String.valueOf(v);
    }

    private static double num(List<Object> a, Map<String, Object> k, int idx, String key, double def) {
        if (idx >= 0 && a.size() > idx && a.get(idx) != null) return PyScript.num(a.get(idx));
        Object v = k.get(key);
        return v == null ? def : PyScript.num(v);
    }

    private static List<String> strList(Object obj) {
        if (obj == null) return List.of();
        var out = new ArrayList<String>();
        if (obj instanceof List<?> list) {
            for (var item : list) if (item != null) out.add(String.valueOf(item));
        } else if (obj instanceof Tuple t) {
            for (var item : t.items()) if (item != null) out.add(String.valueOf(item));
        }
        return out;
    }
}
