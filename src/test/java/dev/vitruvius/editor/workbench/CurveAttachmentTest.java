package dev.vitruvius.editor.workbench;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CurveAttachmentTest {
    @Test
    void computesOrthonormalFrameWithStationElevationAndSignedOffset() {
        Curve line = new Curve(List.of(new Vec3d(0, 10, 0), new Vec3d(40, 10, 0)), false);
        var att = new CurveAttachment.Attachment("end_a", line, 20.0, 5.0, -10.0, 10.0, 0.0, 3.0, 7.0, "Offset_A");
        var frame = att.frame();

        assertEquals(25.0, frame.station(), 1e-6);
        assertEquals(25.0, frame.origin().x(), 1e-6);
        assertEquals(10.0, frame.elevation(), 1e-6);
        assertEquals(1.0, frame.tangent().x(), 1e-6);
        assertEquals(0.0, frame.tangent().dot(frame.right()), 1e-6);
        assertEquals(0.0, frame.tangent().dot(frame.up()), 1e-6);
        assertEquals(0.0, frame.right().dot(frame.up()), 1e-6);
        assertFalse(att.outOfRange());

        var handle = att.toHandle(new Origin(List.of(), "n1"));
        assertEquals(Handle.Kind.AXIS, handle.kind);
        assertEquals(-10.0, handle.minimum);
        assertEquals(10.0, handle.maximum);

        var spanGuide = att.spanGuide(new Origin(List.of(), "n1"));
        assertTrue(spanGuide.points().size() >= 2);
    }

    @Test
    void handlesPointReversalWidthChangesSharpBendsAndConflictingEndpoints() {
        // Reversed curve produces opposite tangent and stays valid
        Curve fwd = new Curve(List.of(new Vec3d(0, 0, 0), new Vec3d(20, 0, 0)), false);
        Curve rev = new Curve(List.of(new Vec3d(20, 0, 0), new Vec3d(0, 0, 0)), false);
        var f1 = CurveAttachment.frameAt(fwd, 10.0);
        var f2 = CurveAttachment.frameAt(rev, 10.0);
        assertEquals(-f1.tangent().x(), f2.tangent().x(), 1e-6);
        assertEquals(f1.origin().x(), f2.origin().x(), 1e-6);

        // Sharp bend with wide swept width triggers pinch diagnostic
        Curve bend = new Curve(List.of(new Vec3d(0, 0, 0), new Vec3d(10, 0, 0), new Vec3d(10, 0, 10)), false);
        var wideAtt = new CurveAttachment.Attachment("wide", bend, 10.0, 0.0, -5.0, 5.0, 0.0, 6.0, 3.0, null);
        var pinchDiags = CurveAttachment.validateSweep(List.of(wideAtt), new GraphEvaluator.Geometry(), null, new Origin(List.of(), "n1"));
        assertTrue(pinchDiags.stream().anyMatch(d -> d.id().contains("pinch") || d.id().contains("sharp")),
                "Expected sharp-bend swept-width diagnostic: " + pinchDiags);

        // Conflicting opposing endpoints overlapping in station/width
        var a1 = new CurveAttachment.Attachment("a1", fwd, 6.0, 4.0, -10.0, 10.0, 0.0, 3.0, 3.0, "A1");
        var a2 = new CurveAttachment.Attachment("a2", fwd, 14.0, -4.0, -10.0, 10.0, 0.0, 3.0, 3.0, "A2");
        var conflictDiags = CurveAttachment.validateSweep(List.of(a1, a2), new GraphEvaluator.Geometry(), null, new Origin(List.of(), "n1"));
        assertTrue(conflictDiags.stream().anyMatch(d -> d.id().contains("conflict")),
                "Expected conflicting-endpoints diagnostic: " + conflictDiags);

        // Out-of-range offset flags error with affected control
        var oor = new CurveAttachment.Attachment("oor", fwd, 10.0, 15.0, -6.0, 6.0, 0.0, 2.0, 3.0, "Fork_Offset");
        assertTrue(oor.outOfRange());
        var oorDiags = CurveAttachment.validateSweep(List.of(oor), new GraphEvaluator.Geometry(), null, new Origin(List.of(), "n1"));
        assertTrue(oorDiags.stream().anyMatch(d -> d.id().contains("range") && d.blocks()),
                "Expected blocking out-of-range diagnostic: " + oorDiags);

        // Clearance violation check
        GraphEvaluator.Geometry geo = new GraphEvaluator.Geometry();
        geo.put(new dev.vitruvius.editor.core.Vec3i(10, 2, 0), new GraphEvaluator.Cell("minecraft:stone", null));
        var clearAtt = new CurveAttachment.Attachment("clr", fwd, 10.0, 0.0, -5.0, 5.0, 0.0, 2.0, 5.0, null);
        var clrDiags = CurveAttachment.validateSweep(List.of(clearAtt), geo, null, new Origin(List.of(), "n1"));
        assertTrue(clrDiags.stream().anyMatch(d -> d.id().contains("clearance")),
                "Expected clearance diagnostic: " + clrDiags);
    }
}
