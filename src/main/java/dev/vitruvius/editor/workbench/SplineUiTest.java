package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.ui.Keymap;
import dev.vitruvius.editor.workbench.AssemblyGraph.*;
import imgui.ImGui;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import static org.lwjgl.glfw.GLFW.*;

/**
 * The viewport handles and spline mode in the running game ({@code -Dvitruvius.uitest=splines}): pointer events go through
 * ImGui's queue and keys through the workbench's own entry point, on successive frames.
 */
public final class SplineUiTest {
    private final EditorSession s;
    private final WorkbenchWindow w;
    private final BiConsumer<String,BooleanSupplier> step;
    private final Keymap.Lookup keys;
    private AssemblyGraph before;
    private float[] at;

    private SplineUiTest(EditorSession s, Keymap.Lookup keys, BiConsumer<String,BooleanSupplier> step) { this.s = s; w = s.workbench; this.keys = keys;
        // the real cursor keeps reporting its own place: put the pointer back on every frame
        this.step = (label, ready) -> step.accept(label, () -> { if (at != null) ImGui.getIO().addMousePosEvent(at[0], at[1]); return ready.getAsBoolean(); });
    }

    public static void add(EditorSession s, Keymap.Lookup keys, BiConsumer<String,BooleanSupplier> step) { new SplineUiTest(s, keys, step).all(); }

    private static final Vec3d[] RETRACED = {v(0,0,0), v(28,0,0), v(28,0,11), v(28,10,11), v(28,0,11), v(28,0,-5)};
    private static Vec3d v(double x, double y, double z) { return new Vec3d(x, y, z); }

    private void all() {
        run("open the ice pipe", () -> { w.selfTestExample("ice_pipe"); s.workspaces.request(dev.vitruvius.editor.view.Workspaces.Kind.ASSEMBLY); });
        settled("ice pipe");
        run("perspective", () -> { w.selfTestLayout("MODEL"); if (!view().perspective) view().view("view.ortho"); });
        shot("icepipe");

        // the exposed route, by keyboard: Tab, extrude to exact lengths
        route("start short", v(0,0,0), v(4,0,0));
        run("select the Curve node", () -> w.reveal(new Origin(List.of(), node("Route").id)));
        hoverViewport();
        key("Tab", GLFW_KEY_TAB, 0);
        run("edit mode", () -> { check(o().editing(), "Tab did not start spline editing"); check(Objects.equals(o().spline().active(), 1), "the end is not selected"); });
        type("E X 24"); settled("extruded"); points("one extrusion", v(0,0,0), v(4,0,0), v(28,0,0));
        type("E Z 11"); type("E Y 10"); type("E Z -16");
        settled("route"); points("four extrusions", v(0,0,0), v(4,0,0), v(28,0,0), v(28,0,11), v(28,10,11), v(28,10,-5));
        run("no problems", () -> check(problems().isEmpty(), "unexpected: " + problems()));
        run("fit", () -> view().fit());
        shot("spline-mode");

        // provisional extrude, constraint, cancel
        run("remember", () -> before = w.root().copy());
        key("extrude", GLFW_KEY_E, 0); key("X", GLFW_KEY_X, 0); key("1", GLFW_KEY_1, 0); key("2", GLFW_KEY_2, 0);
        run("provisional", () -> check(o().spline().data().points().getLast().equals(v(40,10,-5)), "provisional point is " + o().spline().data().points().getLast()));
        shot("extrude-hud");
        key("Escape", GLFW_KEY_ESCAPE, 0);
        run("cancel restores the graph", () -> check(same(before), "Escape left a change"));
        settled("cancel");

        // undo and redo of one extrusion
        key("undo", GLFW_KEY_Z, GLFW_MOD_CONTROL);
        points("undo removes the last extrusion", v(0,0,0), v(4,0,0), v(28,0,0), v(28,0,11), v(28,10,11));
        key("redo", GLFW_KEY_Y, GLFW_MOD_CONTROL);
        points("redo", v(0,0,0), v(4,0,0), v(28,0,0), v(28,0,11), v(28,10,11), v(28,10,-5));

        // a segment along an axis
        key("segments", GLFW_KEY_M, 0);
        run("pick segment 2", () -> o().spline().clickSpan(2, false));
        type("G X 4"); settled("segment");
        run("segment moved, right angles kept", () -> {
            var d = SplineData.of(node("Route"));
            check(d.points().get(2).equals(v(32,0,0)) && d.points().get(3).equals(v(32,0,11)), "segment is at " + d.points());
            for (int i = 0; i < d.spans(); i++) check(SplineRouting.axis(d.points().get(i), d.points().get(d.end(i))) >= 0, "segment " + i + " is diagonal: " + d.points());
        });
        key("undo", GLFW_KEY_Z, GLFW_MOD_CONTROL);
        key("whole", GLFW_KEY_M, 0); key("points", GLFW_KEY_M, 0);
        settled("undo");

        // the vertical gizmo with the pointer
        run("select the elevator's top", () -> o().spline().click(id(4), false));
        frames(3);
        dragTo("vertical gizmo", () -> o().gizmoAt(1), 0, -60);
        settled("gizmo");
        run("elevator is higher", () -> { var p = SplineData.of(node("Route")).points(); check(p.get(4).y() > 10 && p.get(4).x() == 28 && p.get(4).z() == 11, "point 4 is " + p.get(4)); check(p.get(5).y() == p.get(4).y(), "the level section after it did not follow"); });
        shot("gizmo");
        key("undo", GLFW_KEY_Z, GLFW_MOD_CONTROL);
        points("one undo for the whole drag", v(0,0,0), v(4,0,0), v(28,0,0), v(28,0,11), v(28,10,11), v(28,10,-5));
        settled("gizmo undo");

        // the required regression
        route("retraced elevator", RETRACED);
        settled("retraced");
        run("fit", () -> view().fit());
        run("retraced elevator is explained", () -> {
            var d = w.geometry().notes.diagnostics.stream().filter(x -> x.pointIds().containsAll(List.of(2, 3, 4))).findFirst();
            check(d.isPresent(), "nothing names points 2, 3 and 4: " + problems());
            check(d.get().segments().containsAll(List.of(2, 3)), "segments " + d.get().segments());
            check(Diagnostic.blockReason(w.geometry()) != null, "placement is not blocked");
            check(!w.geometry().blocks.isEmpty(), "the preview is gone");
        });
        shot("retraced");
        run("select point 4", () -> o().spline().click(id(4), false));
        type("G Y 10"); 
        run("select the last point", () -> o().spline().click(o().spline().base().ids().getLast(), false));
        settled("lifted");
        run("remove the doubled point", () -> { o().spline().click(id(4), false); });
        key("delete", GLFW_KEY_X, 0);
        run("select the end", () -> o().spline().click(o().spline().base().ids().getLast(), false));
        run("lift the end if it stayed low", () -> { if (o().spline().base().points().getLast().y() == 0) o().spline().click(o().spline().base().ids().getLast(), false); });
        settled("corrected");
        run("corrected in the viewport", () -> { check(problems().isEmpty(), SplineData.of(node("Route")).points() + " still has " + problems()); check(Diagnostic.blockReason(w.geometry()) == null, "still blocked"); });
        points("the corrected route", v(0,0,0), v(28,0,0), v(28,0,11), v(28,10,11), v(28,10,-5));
        shot("corrected");

        // adding a point keeps its coordinates
        run("insert after point 3", () -> { o().insertAfter(id(3), SplineEditor.Insert.INHERIT); check(o().spline().base().points().get(4).equals(v(28,10,11)), "inserted at " + o().spline().base().points().get(4)); check(o().spline().active().equals(o().spline().base().ids().get(4)), "the new point is not selected"); });
        settled("coincident points");
        run("a new point is not an error yet", () -> check(w.geometry().notes.diagnostics.stream().allMatch(d -> o().provisional(d)), "reported: " + problems()));
        shot("coincident");
        key("undo", GLFW_KEY_Z, GLFW_MOD_CONTROL);
        key("leave", GLFW_KEY_TAB, 0);
        settled("left edit mode");
        run("mode is off", () -> check(!o().editing(), "Tab did not leave the mode"));

        // handles with the pointer
        run("nothing selected", () -> w.reveal(new Origin(List.of(), w.root().output)));
        frames(3);
        run("remember", () -> before = w.root().copy());
        click("flow direction", () -> o().handleAt("direction"));
        settled("reversed");
        run("reverse flow is on", () -> check(input("Reverse flow").value != 0, "the arrow did not reverse the flow"));
        shot("reversed");
        click("flow direction again", () -> o().handleAt("direction"));
        settled("forwards");
        run("and off", () -> check(input("Reverse flow").value == 0, "the arrow did not switch back"));
        double[] length = {0};
        run("length before", () -> length[0] = ParamBinding.of(w.root(), handle("length").source, "length").number());
        dragTo("length handle", () -> o().handleAt("length"), -30, 40);
        settled("trimmed");
        run("length changed, curve did not", () -> {
            double now = ParamBinding.of(w.root(), handle("length").source, "length").number();
            check(now != length[0] && now < 55 && w.geometry().blocks.size() < 320, "length went from " + length[0] + " to " + now + " with " + w.geometry().blocks.size() + " blocks");
            check(SplineData.of(node("Route")).points().size() == 5, "the curve was edited");
        });
        shot("length");
        key("undo", GLFW_KEY_Z, GLFW_MOD_CONTROL);
        settled("length undo");

        // the camera stays usable, and both projections work
        run("orthographic", () -> view().view("view.ortho"));
        settled("ortho");
        shot("ortho");
        dragTo("route point in orthographic view", () -> o().handleAt("route"), 0, 0);
        run("a route point starts the editor", () -> check(o().editing(), "clicking the route did not open it"));
        key("leave", GLFW_KEY_ESCAPE, 0); hoverViewport(); key("leave", GLFW_KEY_TAB, 0);
        run("perspective again", () -> { check(!o().editing(), "still editing"); view().view("view.ortho"); });

        // the route of a nested asset, from the top level
        run("nest the pipe", () -> { w.edit("Group", () -> { var g = w.root(); GraphEdits.group(g, g.nodes.stream().filter(n -> n.op != Op.OUTPUT).toList()).name = "Nested"; }); w.reveal(new Origin(List.of(), w.root().output)); });
        settled("nested");
        hoverViewport();
        key("Tab", GLFW_KEY_TAB, 0);
        run("edits the nested route", () -> check(o().editing() && w.scopePath().isEmpty(), "the nested route did not open from the top level"));
        type("E X -7"); settled("nested edit");
        run("nested route changed", () -> { Node n = GraphOps.require(GraphOps.require(w.root(), "Nested").assembly, "Route"); check(n.curvePoints.getLast().equals(v(21,10,-5)), "nested route ends at " + n.curvePoints.getLast()); });
        shot("nested");

        // save, reopen
        Path[] saved = {null};
        run("save and reopen", () -> {
            try {
                saved[0] = w.mcpHost().save("Spline test " + UUID.randomUUID().toString().substring(0, 8));
                before = w.root().copy();
                w.mcpHost().open(saved[0]);
                check(same(before), "the reopened graph differs");
            } catch (Exception e) { throw new IllegalStateException(e); }
        });
        settled("reopened");
        dev.vitruvius.editor.core.Vec3i[] put = {null};
        run("place it in the world", () -> {
            var project = s.scene().activeProject();
            check(s.linkAssembly(project.id(), saved[0]), "the pipe was not placed");
            put[0] = project.children().getLast().localTransform().pos();
        });
        step.accept("the pipe stands in the world", () -> {
            for (int y = -2; y <= 2; y++) if ("minecraft:packed_ice".equals(dev.vitruvius.scene.LiveScene.shared().blockStateAt(put[0].x() + 10, put[0].y() + y, put[0].z()))) return true;
            return false;
        });
        run("a retraced pipe is refused", () -> {
            Path bad = saved[0].resolveSibling("Bad " + saved[0].getFileName());
            try {
                var lasm = dev.vitruvius.editor.io.AssemblyIo.read(saved[0]);
                SplineData.of(List.of(RETRACED)).applyTo(GraphOps.require(GraphOps.require(lasm.graph, "Nested").assembly, "Route"));
                dev.vitruvius.editor.io.AssemblyIo.write(lasm, bad);
                int before = s.scene().activeProject().children().size();
                check(!s.linkAssembly(s.scene().activeProject().id(), bad) && s.scene().activeProject().children().size() == before, "it was placed");
                Files.deleteIfExists(bad);
            } catch (java.io.IOException e) { throw new IllegalStateException(e); }
        });

        // a new spline, drawn with clicks
        run("new document", () -> { w.selfTestExample("wall"); });
        settled("wall");
        shot("wall");
        dragTo("wall end", () -> o().handleAt(handleOf(Handle.Kind.POSITION).id), 70, 10);
        settled("wall dragged");
        run("the wall follows", () -> check(w.selfTestCanUndo(), "nothing changed"));
        run("create a spline", () -> { view().view("view.top"); o().create(); });
        for (int i = 0; i < 3; i++) { int k = i; click("spline point " + i, () -> new float[]{view().left() + view().width() * (.3f + .2f * k), view().top() + view().height() * (k == 1 ? .4f : .6f)}); frames(12); }
        key("Enter", GLFW_KEY_ENTER, 0);
        run("three points", () -> check(o().spline() != null && o().spline().base().size() == 3 && !o().busy(), "the new spline has " + (o().spline() == null ? "gone" : o().spline().base().points())));
        shot("drawn");

        for (String e : List.of("tower", "tree")) {
            run("open " + e, () -> { w.selfTestExample(e); view().view("view.front"); for (int i = 0; i < 2; i++) { view().view("view.orbit.up"); view().view("view.orbit.left"); } view().perspective = true; });
            settled(e);
            shot(e);
        }
        dragTo("tree handle", () -> o().handleAt(handleOf(Handle.Kind.AXIS).id), 0, -50);
        settled("tree dragged");
        run("the tree follows", () -> check(w.selfTestCanUndo(), "nothing changed"));
        run("invalid graph keeps its handles", () -> {
            int handles = w.geometry().notes.handles.size();
            w.edit("Break", () -> w.root().nodes.stream().filter(n -> n.op == Op.PYTHON).findFirst().orElseThrow().code += "\nraise_an_error(1)\n");
            check(handles > 0, "no handles");
        });
        step.accept("the failure is reported", () -> w.failure() != null);
        run("handles stay", () -> check(!w.geometry().notes.handles.isEmpty() && !w.geometry().blocks.isEmpty(), "the last valid preview is gone"));
        frames(5);
        shot("stale");
        run("frame cost", () -> System.out.printf(Locale.ROOT, "VITUI overlay: %.2f ms on average, %.2f ms at most%n", o().costMean(), o().costMost()));
        step.accept("every check", () -> { check(failed.isEmpty(), failed.size() + " failed: " + failed); return true; });
    }

    // ------------------------------------------------------------------ steps

    private ViewportOverlay o() { return w.selfTestOverlay(); }
    private SolidView view() { return w.selfTestView(); }
    private Node node(String name) { return GraphOps.require(w.root(), name); }
    private Node input(String name) { return GraphOps.require(node("Ice pipe").assembly, name); }
    private int id(int point) { return o().spline().base().ids().get(point); }
    private Handle handle(String id) { return w.geometry().notes.handles.stream().filter(h -> h.id.equals(id)).findFirst().orElseThrow(() -> new IllegalStateException("no handle " + id)); }
    private Handle handleOf(Handle.Kind kind) { return w.geometry().notes.handles.stream().filter(h -> h.kind == kind).findFirst().orElseThrow(); }
    private List<String> problems() { return w.geometry().notes.diagnostics.stream().filter(d -> d.severity() != Diagnostic.Severity.INFO).map(Diagnostic::text).toList(); }
    private boolean same(AssemblyGraph g) { return AssemblyGraph.JSON.toJson(g).equals(AssemblyGraph.JSON.toJson(w.root().copy())); }
    private static void check(boolean ok, String why) { if (!ok) throw new IllegalStateException(why); }

    private final List<String> failed = new ArrayList<>();
    /** A failed check is noted and the run goes on, so that one start of the game reports all of them. */
    private void run(String label, Runnable action) {
        step.accept(label, () -> {
            try { action.run(); }
            catch (RuntimeException e) { failed.add(label); System.out.println("VITUI WRONG " + label + ": " + e); }
            return true;
        });
    }
    private void frames(int n) { int[] left = {n}; step.accept(n + " frames", () -> --left[0] <= 0); }
    private void settled(String what) { frames(3); step.accept("preview of " + what, () -> w.previewReady() || w.failure() != null && !w.statsStale()); frames(2); }
    private void route(String label, Vec3d... points) { run(label, () -> { Node n = node("Route"); w.edit(label, () -> SplineData.of(List.of(points)).applyTo(n)); }); }
    private void points(String label, Vec3d... want) { frames(2); run(label, () -> check(SplineData.of(node("Route")).points().equals(List.of(want)), label + ": route is " + SplineData.of(node("Route")).points())); }
    private void key(String label, int key, int mods) { run("key " + label, () -> w.key(s, key, mods, keys)); frames(2); }
    /** "E X 28" and Enter. */
    private void type(String what) {
        for (char c : what.toCharArray()) if (c != ' ') key(String.valueOf(c), c == '-' ? GLFW_KEY_MINUS : c, 0);
        run("typing " + what, () -> check(o().busy(), "nothing is running: area " + w.selfTestArea() + ", hovered " + view().hovered + ", active " + o().spline().active() + ", note '" + o().spline().note() + "'"));
        key("Enter", GLFW_KEY_ENTER, 0);
    }
    private void hoverViewport() {
        frames(1);
        step.accept("pointer over the viewport", () -> { point(view().left() + view().width() * .06f, view().top() + view().height() * .5f); return view().hovered; });
        frames(3);
    }
    private void point(float x, float y) { at = new float[]{x, y}; ImGui.getIO().addMousePosEvent(x, y); }
    private void click(String label, Supplier<float[]> at) { dragTo(label, at, 0, 0); }
    private void dragTo(String label, Supplier<float[]> at, float dx, float dy) {
        float[][] from = {null};
        step.accept("point at " + label, () -> { float[] p = at.get(); point(p[0], p[1]); from[0] = p; return view().hovered; });
        for (int i = 0; i < 3; i++) run("hold still", () -> point(from[0][0], from[0][1]));
        run("press " + label, () -> { point(from[0][0], from[0][1]); ImGui.getIO().addMouseButtonEvent(0, true); });
        for (int i = 1; i <= 12; i++) { float t = i / 12f; run("drag", () -> point(from[0][0] + dx * t, from[0][1] + dy * t)); }
        run("release " + label, () -> { point(from[0][0] + dx, from[0][1] + dy); ImGui.getIO().addMouseButtonEvent(0, false); });
        frames(3);
    }
    /** Holds still while a script outside the game captures the window. */
    private void shot(String name) {
        if (!Boolean.getBoolean("vitruvius.uitest.screenshots")) return;
        long[] start = {0};
        frames(5);
        step.accept("screenshot " + name, () -> {
            if (start[0] == 0) { start[0] = System.nanoTime(); System.out.println("VITUI SHOT " + name + " " + ProcessHandle.current().pid()); }
            return System.nanoTime() - start[0] > 1_500_000_000L;
        });
    }
}
