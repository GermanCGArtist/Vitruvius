package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Vec3i;

import java.util.*;
import java.util.function.BiPredicate;

/**
 * Reusable curve attachment primitive providing station, tangent, elevation, orthonormal local frame,
 * signed offset with optional limits, constrained handle/span guides, and swept-width/clearance validation.
 */
public final class CurveAttachment {
    private CurveAttachment() {}

    /** Orthonormal local reference frame at a station along a {@link Curve}. */
    public record Frame(Vec3d origin, Vec3d tangent, Vec3d right, Vec3d up, double station, double elevation) {}

    /** Computes a robust orthonormal frame at {@code station} along {@code curve}. */
    public static Frame frameAt(Curve curve, double station) {
        if (curve == null || curve.points().isEmpty()) {
            return new Frame(Vec3d.ZERO, new Vec3d(1, 0, 0), new Vec3d(0, 0, 1), Vec3d.UP, 0.0, 0.0);
        }
        double total = curve.length();
        double s = Math.clamp(station, 0.0, total);
        Vec3d origin = curve.at(s);
        double eps = Math.min(0.25, Math.max(1e-3, total * 0.005));
        Vec3d a = curve.at(Math.max(0.0, s - eps));
        Vec3d b = curve.at(Math.min(total, s + eps));
        Vec3d d = b.sub(a);
        Vec3d tangent = d.length() > 1e-9 ? d.normalize() : fallbackTangent(curve);
        Vec3d worldUp = Math.abs(tangent.y()) > 0.95 ? new Vec3d(0, 0, 1) : Vec3d.UP;
        Vec3d right = tangent.cross(worldUp);
        right = right.length() > 1e-9 ? right.normalize() : new Vec3d(0, 0, 1);
        Vec3d up = right.cross(tangent).normalize();
        return new Frame(origin, tangent, right, up, s, origin.y());
    }

    private static Vec3d fallbackTangent(Curve c) {
        if (c.points().size() >= 2) {
            Vec3d d = c.points().get(1).sub(c.points().get(0));
            if (d.length() > 1e-9) return d.normalize();
        }
        return new Vec3d(1, 0, 0);
    }

    /** A station-attached control point/feature with signed offset, limits, swept half-width, and clearance. */
    public record Attachment(
            String id,
            Curve host,
            double baseStation,
            double signedOffset,
            Double minOffset,
            Double maxOffset,
            double lateralOffset,
            double halfWidth,
            double clearanceHeight,
            String parameter
    ) {
        public boolean outOfRange() {
            if (minOffset != null && signedOffset < minOffset - 1e-9) return true;
            if (maxOffset != null && signedOffset > maxOffset + 1e-9) return true;
            return false;
        }

        public double clampedOffset() {
            double v = signedOffset;
            if (minOffset != null) v = Math.max(minOffset, v);
            if (maxOffset != null) v = Math.min(maxOffset, v);
            return v;
        }

        public double effectiveStation() {
            return Math.clamp(baseStation + clampedOffset(), 0.0, host == null ? 0.0 : host.length());
        }

        public Frame frame() {
            Frame f = frameAt(host, effectiveStation());
            if (Math.abs(lateralOffset) > 1e-9) {
                Vec3d shifted = f.origin().add(f.right().scale(lateralOffset));
                return new Frame(shifted, f.tangent(), f.right(), f.up(), f.station(), shifted.y());
            }
            return f;
        }

        public double spanStart() {
            return Math.max(0.0, Math.min(baseStation, effectiveStation()));
        }

        public double spanEnd() {
            double len = host == null ? 0.0 : host.length();
            return Math.min(len, Math.max(baseStation, effectiveStation()));
        }

        /** Emits a constrained axis handle along the tangent with optional min/max limits. */
        public Handle toHandle(Origin source) {
            Frame f = frame();
            Handle h = new Handle();
            h.id = id;
            h.kind = Handle.Kind.AXIS;
            h.source = source;
            h.position = f.origin();
            h.axis = f.tangent();
            h.minimum = minOffset;
            h.maximum = maxOffset;
            h.label = id;
            h.bindings = (parameter == null || parameter.isBlank()) ? List.of()
                    : List.of(new Handle.Binding("value", parameter, HandleMapping.DIRECT));
            return h;
        }

        /** Emits a guide highlighting the affected station span along the host curve. */
        public Guide spanGuide(Origin source) {
            double s0 = spanStart(), s1 = spanEnd();
            List<Vec3d> pts = new ArrayList<>();
            if (host != null && !host.points().isEmpty()) {
                if (s1 - s0 < 1e-6) {
                    pts.add(host.at(Math.max(0, s0 - 0.5)));
                    pts.add(host.at(Math.min(host.length(), s0 + 0.5)));
                } else {
                    pts.addAll(host.trim(s0, s1).points());
                }
            }
            int color = outOfRange() ? 0xF05050 : 0x4DE8F0;
            return new Guide(id + "_span", Guide.Kind.LINE, pts, null, 0, id, color, 2.5, 0.9, false, false, false, true, source, Placement.IDENTITY);
        }
    }

    /**
     * Validates out-of-range offsets, sharp-bend swept-width pinch, pairwise conflicting endpoint spans,
     * vertical clearance, and an optional caller-supplied block validator callback.
     */
    public static List<Diagnostic> validateSweep(
            List<Attachment> attachments,
            GraphEvaluator.Geometry geometry,
            BiPredicate<Vec3i, GraphEvaluator.Cell> customValidator,
            Origin source
    ) {
        List<Diagnostic> diags = new ArrayList<>();
        if (attachments == null || attachments.isEmpty()) return diags;

        for (Attachment a : attachments) {
            Frame f = a.frame();
            // 1. Out-of-range limit check
            if (a.outOfRange()) {
                diags.add(new Diagnostic(
                        a.id() + "_out_of_range", Diagnostic.Severity.ERROR,
                        "Attachment offset out of range",
                        "Attachment '" + a.id() + "' offset " + a.signedOffset() + " is outside [" + a.minOffset() + ", " + a.maxOffset() + "].",
                        source, null, List.of(), List.of(), List.of(), List.of(f.origin()), List.of(),
                        "Reset or clamp '" + (a.parameter() != null ? a.parameter() : a.id()) + "' within allowed limits.",
                        a.parameter() == null ? List.of() : List.of(new Diagnostic.Fix(Diagnostic.FixKind.SET_PARAMETER, "Clamp offset", List.of(), a.clampedOffset(), a.parameter())),
                        true, Placement.IDENTITY));
            }

            // 2. Sharp-bend swept-width pinch check
            if (a.halfWidth() > 0 && a.host() != null && a.host().points().size() >= 3) {
                double s = a.effectiveStation();
                double dProbe = Math.min(2.0, Math.max(0.5, a.host().length() * 0.1));
                Frame fPrev = frameAt(a.host(), Math.max(0.0, s - dProbe));
                Frame fNext = frameAt(a.host(), Math.min(a.host().length(), s + dProbe));
                double dot = Math.clamp(fPrev.tangent().dot(fNext.tangent()), -1.0, 1.0);
                double angle = Math.acos(dot);
                double arc = Math.max(1e-6, fNext.station() - fPrev.station());
                double radius = angle > 1e-4 ? arc / angle : Double.POSITIVE_INFINITY;
                if (radius < a.halfWidth()) {
                    diags.add(new Diagnostic(
                            a.id() + "_sharp_pinch", Diagnostic.Severity.WARNING,
                            "Sharp bend pinches swept width",
                            String.format(Locale.ROOT, "Attachment '%s' bend radius %.2f < half-width %.2f.", a.id(), radius, a.halfWidth()),
                            source, null, List.of(), List.of(), List.of(), List.of(f.origin()), List.of(),
                            "Widen bend radius or reduce swept width.", List.of(), false, Placement.IDENTITY));
                }
            }

            // 3. Vertical clearance check
            if (a.clearanceHeight() > 0 && geometry != null && !geometry.blocks.isEmpty()) {
                int steps = Math.max(1, (int) Math.ceil(a.clearanceHeight()));
                Vec3i base = f.origin().toVec3i();
                for (int y = 1; y <= steps; y++) {
                    Vec3i probe = new Vec3i(base.x(), base.y() + y, base.z());
                    GraphEvaluator.Cell cell = geometry.blocks.get(probe);
                    if (cell != null && !BlockMask.air(cell.state())) {
                        diags.add(new Diagnostic(
                                a.id() + "_clearance", Diagnostic.Severity.WARNING,
                                "Vertical clearance blocked",
                                "Attachment '" + a.id() + "' blocked by " + cell.state() + " at " + probe.x() + "," + probe.y() + "," + probe.z() + ".",
                                source, null, List.of(), List.of(), List.of(), List.of(Vec3d.of(probe)), List.of(),
                                "Raise overhead deck or adjust attachment elevation.", List.of(), false, Placement.IDENTITY));
                        break;
                    }
                }
            }

            // 4. Optional custom block validator callback
            if (customValidator != null && geometry != null) {
                Vec3i base = f.origin().toVec3i();
                GraphEvaluator.Cell cell = geometry.blocks.get(base);
                if (cell != null && !customValidator.test(base, cell)) {
                    diags.add(new Diagnostic(
                            a.id() + "_custom_check", Diagnostic.Severity.WARNING,
                            "Custom attachment check failed",
                            "Custom validator rejected block " + cell.state() + " at attachment '" + a.id() + "'.",
                            source, null, List.of(), List.of(), List.of(), List.of(f.origin()), List.of(),
                            "Review attachment placement.", List.of(), false, Placement.IDENTITY));
                }
            }
        }

        // 5. Pairwise conflicting endpoint spans (same host curve)
        for (int i = 0; i < attachments.size(); i++) {
            for (int j = i + 1; j < attachments.size(); j++) {
                Attachment a = attachments.get(i);
                Attachment b = attachments.get(j);
                if (a.host() != b.host()) continue;
                double dist = Math.abs(a.effectiveStation() - b.effectiveStation());
                double minSep = Math.max(0.0, a.halfWidth() + b.halfWidth());
                if (minSep > 0 && dist < minSep) {
                    diags.add(new Diagnostic(
                            a.id() + "_" + b.id() + "_conflict", Diagnostic.Severity.WARNING,
                            "Conflicting attachment endpoints",
                            String.format(Locale.ROOT, "'%s' and '%s' overlap along host curve (distance %.1f < combined half-width %.1f).",
                                    a.id(), b.id(), dist, minSep),
                            source, null, List.of(), List.of(), List.of(), List.of(a.frame().origin(), b.frame().origin()), List.of(),
                            "Increase separation between opposing endpoints.", List.of(), false, Placement.IDENTITY));
                }
            }
        }
        return diags;
    }
}
