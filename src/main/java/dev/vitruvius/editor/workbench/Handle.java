package dev.vitruvius.editor.workbench;

import java.util.*;

/**
 * A handle declared by a node or a script: where it is, how it looks and which parameters it edits. It holds no behaviour: the
 * viewport reads the declaration and turns pointer movement into parameter edits. Treat it as immutable once published.
 */
public final class Handle implements Cloneable {
    public enum Kind {
        AXIS("Axis"), POSITION("Position"), ROTATION("Rotation"), SCALE("Scale"), RADIUS("Radius"), CURVE("Curve"),
        TOGGLE("Toggle"), DIRECTION("Direction"), CHOICE("Choice"), CONNECTION("Connection");
        public final String label;
        Kind(String label) { this.label = label; }
    }
    public enum ShowWhen { ALWAYS, SELECTED }
    /**
     * What a handle edits: {@code channel} is "value", or "x", "y", "z" of a position or scale; {@code path} names the parameter
     * like a relative reference ({@code <node id>/<parameter>} beside the declaring node, {@code ../<node id>/<parameter>} one level up, one name for its own), with an optional {@code .x}.
     */
    public record Binding(String channel, String path, HandleMapping mapping) {
        public Binding {
            channel = channel == null || channel.isBlank() ? "value" : channel;
            path = path == null ? "" : path;
            mapping = mapping == null ? HandleMapping.DIRECT : mapping;
        }
    }

    public String id = "", label = "", tooltip = "", icon = "", group = "";
    public Kind kind = Kind.AXIS;
    public Vec3d position = Vec3d.ZERO, axis = new Vec3d(1, 0, 0);
    public int color = 0x4DF0A0, hoverColor = 0x7DE8FF, activeColor = 0xFFE066;
    public double size = 1, opacity = 1, snap = 1, sensitivity = 1, radius = 1, snapDistance = 1.5;
    public Double minimum, maximum;
    public boolean screenSize = true, visible = true, enabled = true, xray = true, worldSpace, uniform, required;
    public ShowWhen showWhen = ShowWhen.ALWAYS;
    public int priority, axes = 7;
    public List<Binding> bindings = List.of();
    public List<String> choices = List.of();
    /** Axis handles: a path to slide along instead of a straight axis; the value is the distance along it. */
    public List<Vec3d> along = List.of();
    /** Curve handles: the Curve node to edit, its settings, and the points as they were evaluated. */
    public Origin curve;
    /** Axis and position handles: IDs of control points of {@link #curve} they move, instead of a parameter. */
    public List<Integer> curvePoints = List.of();
    public SplineOptions spline;
    /** Connection handles: "input", "output" or "both", and the types that fit together. */
    public String role = "output", connectionType = "";
    public Origin source;
    public Placement frame = Placement.IDENTITY;

    /** Which handle this is, whatever its place in the declaration order or the values it was made from. */
    public record Key(Origin source, String id) {}
    public Key key() { return new Key(source, id); }

    public Handle copy() { try { return (Handle) clone(); } catch (CloneNotSupportedException e) { throw new AssertionError(e); } }
    Handle moved(Placement outer) { Handle h = copy(); h.frame = frame.then(outer); return h; }

    public Vec3d worldPosition() { return frame.point(position); }
    public Vec3d worldAxis() { return (worldSpace ? axis : frame.direction(axis)).normalize(); }

    /** Whether two sockets fit: opposite roles, the same type (or one without a type), facing each other. */
    public String mismatch(Handle other) {
        boolean roles = role.equals("both") || other.role.equals("both") || !role.equals(other.role);
        if (!roles) return "Both are " + role + "s";
        if (!connectionType.isBlank() && !other.connectionType.isBlank() && !connectionType.equalsIgnoreCase(other.connectionType))
            return connectionType + " does not fit " + other.connectionType;
        if (worldAxis().dot(other.worldAxis()) > -.99) return "They do not face each other";
        return null;
    }

    /** Settings of a Handle node. Position and axis are the node's own vectors, so they can be wired. */
    public static final class Spec implements Cloneable {
        public Kind kind = Kind.AXIS;
        public String handleId = "", label = "", tooltip = "", icon = "", role = "output", connectionType = "";
        public int color = 0x4DF0A0, hoverColor = 0x7DE8FF, activeColor = 0xFFE066, priority, axes = 7;
        public double size = 1, opacity = 1, snap = 1, minimum, maximum = 64, sensitivity = 1, snapDistance = 1.5;
        public boolean limitMin, limitMax, screenSize = true, xray = true, visible = true, enabled = true, worldSpace, uniform, required;
        public ShowWhen showWhen = ShowWhen.ALWAYS;
        public List<Binding> binds = new ArrayList<>();
        public List<String> choices = new ArrayList<>();
        public Spec copy() {
            try {
                Spec s = (Spec) clone();
                s.binds = binds == null ? new ArrayList<>() : new ArrayList<>(binds);
                s.choices = choices == null ? new ArrayList<>() : new ArrayList<>(choices);
                return s;
            } catch (CloneNotSupportedException e) { throw new AssertionError(e); }
        }
        void repair() {
            if (kind == null) kind = Kind.AXIS;
            if (showWhen == null) showWhen = ShowWhen.ALWAYS;
            if (binds == null) binds = new ArrayList<>();
            binds.removeIf(Objects::isNull);
            binds.replaceAll(b -> new Binding(b.channel(), b.path(), b.mapping()));
            if (choices == null) choices = new ArrayList<>();
            choices.removeIf(Objects::isNull);
            if (handleId == null) handleId = "";
            if (label == null) label = "";
            if (tooltip == null) tooltip = "";
            if (icon == null) icon = "";
            if (role == null) role = "output";
            if (connectionType == null) connectionType = "";
        }
        /** The binding of a channel, or null. */
        public Binding bind(String channel) { return binds.stream().filter(b -> b.channel().equals(channel)).findFirst().orElse(null); }
        public void bind(Binding b) { binds.removeIf(o -> o.channel().equals(b.channel())); binds.add(b); }
    }
}
