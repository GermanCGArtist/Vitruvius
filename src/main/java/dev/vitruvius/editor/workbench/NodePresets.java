package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.workbench.AssemblyGraph.*;
import dev.vitruvius.editor.workbench.Annotations.CheckSpec;
import java.util.*;
import java.util.function.Consumer;

/** Add-menu entries that are one operator with a setting already made, such as "Axis Handle" for a Handle node. */
public record NodePresets(String category, String label, Op op, Consumer<Node> setup) {
    static final String HANDLES = "Interaction / Handles", GUIDES = "Guides", VALIDATION = "Validation", CURVE = "Curve";

    public static final List<NodePresets> ALL = build();
    private static List<NodePresets> build() {
        List<NodePresets> out = new ArrayList<>();
        for (Handle.Kind kind : Handle.Kind.values()) out.add(new NodePresets(HANDLES, kind.label + " Handle", Op.HANDLE, n -> {
            n.handle.kind = kind;
            switch (kind) {
                case ROTATION -> { n.otherVector = Vec3d.UP; n.handle.snap = 15; }
                case RADIUS -> n.otherVector = Vec3d.UP;
                case CONNECTION -> n.handle.connectionType = "pipe";
                case DIRECTION -> n.handle.choices = new ArrayList<>(List.of("horizontal"));
                default -> { }
            }
        }));
        out.add(new NodePresets(HANDLES, "Merge Handles", Op.HANDLE_OUTPUT, n -> { }));
        out.add(new NodePresets(HANDLES, "Transform Handles", Op.TRANSFORM, n -> { }));
        out.add(new NodePresets(HANDLES, "Handle Switch", Op.SWITCH, n -> { }));
        out.add(new NodePresets(HANDLES, "Handle Output", Op.HANDLE_OUTPUT, n -> { }));
        for (Guide.Kind kind : Guide.Kind.values()) out.add(new NodePresets(GUIDES, kind.label + " Guide", Op.GUIDE, n -> n.guide.kind = kind));
        for (CheckSpec.Kind kind : CheckSpec.Kind.values()) out.add(new NodePresets(VALIDATION, kind.label, Op.VALIDATE, n -> {
            n.check.kind = kind;
            if (kind == CheckSpec.Kind.REPORT_WARNING) n.check.severity = Diagnostic.Severity.WARNING;
        }));
        out.add(new NodePresets(VALIDATION, "Merge Diagnostics", Op.HANDLE_OUTPUT, n -> { }));
        out.add(new NodePresets(VALIDATION, "Validation Gate", Op.VALIDATION_GATE, n -> { }));
        out.add(new NodePresets(CURVE, "Orthogonal curve", Op.CURVE, n -> {
            n.spline.routing = SplineOptions.Routing.ORTHOGONAL_3D;
            n.spline.diagonal = SplineOptions.Diagonal.PRESERVE;
        }));
        out.add(new NodePresets(CURVE, "Bezier curve", Op.CURVE, n -> SplineSpec.type(n, SplineOptions.SplineType.BEZIER)));
        out.add(new NodePresets(CURVE, "Spline Editor", Op.HANDLE, n -> n.handle.kind = Handle.Kind.CURVE));
        return List.copyOf(out);
    }
    static List<NodePresets> in(String category) { return ALL.stream().filter(p -> p.category.equals(category)).toList(); }
    static List<String> categories() { return List.of(HANDLES, GUIDES, VALIDATION); }

    /** Settings of a new node: the preset's, and its name. */
    void apply(Node n) { setup.accept(n); n.name = label; }
}
