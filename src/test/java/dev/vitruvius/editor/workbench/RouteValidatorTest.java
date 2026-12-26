package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.workbench.Diagnostic.*;
import dev.vitruvius.editor.workbench.RouteValidator.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RouteValidatorTest {
    static Vec3d v(double x, double y, double z) { return new Vec3d(x, y, z); }
    static final Origin SOURCE = new Origin(List.of(), "check");
    static List<Diagnostic> check(Rules rules, Vec3d... p) {
        return RouteValidator.check(Route.of(SplineData.of(List.of(p)).curve(SplineOptions.SplineType.POLYLINE, new Origin(List.of(), "curve"))), rules, SOURCE);
    }
    static Rules rules(double min, int clearance, Check... c) { return new Rules(EnumSet.copyOf(List.of(c)), min, clearance, Severity.ERROR); }

    static final Vec3d[] BROKEN = {v(0,0,0), v(28,0,0), v(28,0,11), v(28,10,11), v(28,0,11), v(28,0,-5)};
    static final Vec3d[] FIXED = {v(0,0,0), v(28,0,0), v(28,0,11), v(28,10,11), v(28,10,-5)};

    @Test void overlappingShaftIsNamedAndExplained() {
        var found = check(Rules.BASIC, BROKEN);
        var shaft = found.getFirst();
        assertEquals("Point 4 overlaps Point 2", shaft.title());
        assertEquals("The route returns through the existing elevator shaft.", shaft.message());
        assertEquals("Move Point 4 horizontally before descending.", shaft.suggestion());
        assertEquals(List.of(2, 3, 4), shaft.points());
        assertEquals(List.of(2, 3), shaft.segments());
        assertTrue(shaft.blocks());
        assertTrue(found.stream().allMatch(d -> d.severity() == Severity.ERROR));
        assertEquals(new Origin(List.of(), "curve"), shaft.curve());
    }
    @Test void correctedRouteIsClean() { assertEquals(List.of(), check(Rules.BASIC, FIXED)); }

    @Test void removingTheWayBackGivesTheCorrectedRoute() {
        var data = SplineData.of(List.of(BROKEN));
        var fix = check(Rules.BASIC, BROKEN).getFirst().fixes().getFirst();
        assertEquals(FixKind.REMOVE_RETRACE, fix.kind());
        assertEquals(List.of(FIXED), QuickFix.apply(data, fix).points());
        var shifted = QuickFix.apply(data, check(Rules.BASIC, BROKEN).getFirst().fixes().get(1));
        assertEquals(List.of(), check(rules(0, 0, Check.RETRACE, Check.DUPLICATES, Check.DIAGONAL), shifted.points().toArray(Vec3d[]::new)));
    }

    @Test void validElevatorCrossingAboveAndRealCrossingDiffer() {
        assertEquals(List.of(), check(Rules.BASIC, v(0,0,0), v(5,0,0), v(5,6,0), v(10,6,0)));
        assertEquals(List.of(), check(Rules.BASIC, v(0,0,0), v(10,0,0), v(10,0,5), v(10,4,5), v(5,4,5), v(5,4,-5)), "over the first run");
        var hit = check(Rules.BASIC, v(0,0,0), v(10,0,0), v(10,0,5), v(5,0,5), v(5,0,-5));
        assertEquals(1, hit.size());
        assertEquals("Segment 3 → 4 crosses segment 0 → 1", hit.getFirst().title());
        assertEquals("They meet at 5, 0, 0.", hit.getFirst().message());
    }
    @Test void aDuplicatePointIsNotASelfIntersection() {
        var found = check(Rules.BASIC, v(0,0,0), v(5,0,0), v(5,0,0), v(5,0,5));
        assertEquals(1, found.size());
        assertEquals("Points 1 and 2 are at the same place", found.getFirst().title());
        assertEquals(3, QuickFix.apply(SplineData.of(List.of(v(0,0,0), v(5,0,0), v(5,0,0), v(5,0,5))), found.getFirst().fixes().getFirst()).size());
    }
    @Test void laterOverlapOfAPath() {
        var found = check(Rules.BASIC, v(0,0,0), v(10,0,0), v(10,0,3), v(6,0,3), v(6,0,0), v(2,0,0));
        assertTrue(found.stream().anyMatch(d -> d.title().contains("4 → 5 runs over segment 0 → 1")), found.toString());
    }
    @Test void diagonalAndCorner() {
        var found = check(rules(0, 0, Check.DIAGONAL), v(0,0,0), v(5,0,3), v(5,0,9));
        assertEquals("Segment 0 → 1 is diagonal", found.getFirst().title());
        assertEquals("It changes X and Z at once.", found.getFirst().message());
        var fixed = QuickFix.apply(SplineData.of(List.of(v(0,0,0), v(5,0,3), v(5,0,9))), found.getFirst().fixes().getFirst());
        assertEquals(List.of(), check(rules(0, 0, Check.DIAGONAL), fixed.points().toArray(Vec3d[]::new)));
        assertEquals(4, fixed.size());
    }
    @Test void lengthSaysHowMuchIsMissing() {
        var found = check(rules(4, 0, Check.LENGTH), v(0,0,0), v(2,0,0), v(2,0,9));
        assertEquals("Extend the segment by 2 blocks.", found.getFirst().suggestion());
        assertEquals(List.of(v(0,0,0), v(4,0,0), v(4,0,9)), QuickFix.apply(SplineData.of(List.of(v(0,0,0), v(2,0,0), v(2,0,9))), found.getFirst().fixes().getFirst()).points());
    }
    @Test void sharedWallIsFineTouchingRunsAreNot() {
        assertEquals(List.of(), check(rules(0, 2, Check.CLEARANCE), v(0,0,0), v(10,0,0), v(10,0,2), v(0,0,2)));
        var found = check(rules(0, 2, Check.CLEARANCE), v(0,0,0), v(10,0,0), v(10,0,1), v(0,0,1));
        assertEquals(1, found.size());
        assertEquals("Extend segment 1 → 2 by 1 block.", found.getFirst().suggestion());
    }
    @Test void collinearPointIsOnlyInformation() {
        var d = check(rules(0, 0, Check.COLLINEAR), v(0,0,0), v(5,0,0), v(9,0,0)).getFirst();
        assertEquals(Severity.INFO, d.severity());
        assertFalse(d.blocks());
    }
}
