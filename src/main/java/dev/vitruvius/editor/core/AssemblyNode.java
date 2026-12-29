package dev.vitruvius.editor.core;

import com.google.gson.JsonElement;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * A group of parts (objects and sub-assemblies) that moves, arrays and Booleans as one. Its children are the parts,
 * with transforms local to the assembly. When {@code source} is a {@link Link}, the children come from the
 * {@code .lasm} and are not saved in the project; they are read-only.
 */
public final class AssemblyNode extends Node implements HasFront {
    public sealed interface Source permits Local, Link {}

    /** The parts belong to this assembly and are saved with it. */
    public record Local() implements Source {}

    /** The parts are read from this {@code .lasm} (path relative to the project folder, '/' separators). */
    public record Link(String path) implements Source {
        public Link {
            Objects.requireNonNull(path, "path");
        }
    }

    private Transform transform = Transform.IDENTITY;
    private int front;
    private List<Modifier> mods = new ArrayList<>();
    private Source source = new Local();
    private ComponentGroups.GroupingMode groupingMode = ComponentGroups.GroupingMode.AUTHORED;
    private Map<String, JsonElement> paramOverrides = new LinkedHashMap<>();

    public AssemblyNode(UUID id, String name) {
        super(id, name);
    }

    public AssemblyNode(String name) {
        this(Ids.newId(), name);
    }

    @Override
    public boolean isContainer() {
        return true;
    }

    public Transform transform() {
        return transform;
    }

    public void setTransform(Transform t) {
        this.transform = Objects.requireNonNull(t);
    }

    @Override
    public Transform localTransform() {
        return transform;
    }

    @Override
    public int front() {
        return front;
    }

    @Override
    public void setFront(int front) {
        this.front = front;
    }

    public List<Modifier> mods() {
        return mods;
    }

    public void setMods(List<Modifier> mods) {
        this.mods = new ArrayList<>(mods);
    }

    public Source source() {
        return source;
    }

    public void setSource(Source source) {
        this.source = Objects.requireNonNull(source);
    }

    public boolean isLinked() {
        return source instanceof Link;
    }

    public ComponentGroups.GroupingMode groupingMode() {
        return groupingMode;
    }

    public void setGroupingMode(ComponentGroups.GroupingMode mode) {
        this.groupingMode = mode == null ? ComponentGroups.GroupingMode.AUTHORED : mode;
    }

    public Map<String, JsonElement> paramOverrides() {
        return Collections.unmodifiableMap(paramOverrides);
    }

    public void setParamOverrides(Map<String, JsonElement> overrides) {
        this.paramOverrides.clear();
        if (overrides != null) {
            for (Map.Entry<String, JsonElement> e : overrides.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    this.paramOverrides.put(e.getKey(), e.getValue().deepCopy());
                }
            }
        }
    }

    public void setParamOverride(String key, JsonElement value) {
        if (key == null) return;
        if (value == null) paramOverrides.remove(key);
        else paramOverrides.put(key, value.deepCopy());
    }

    public void clearParamOverride(String key) {
        if (key != null) paramOverrides.remove(key);
    }

    @Override
    protected boolean fieldsEqual(Node other) {
        AssemblyNode o = (AssemblyNode) other;
        return transform.equals(o.transform)
                && front == o.front
                && mods.equals(o.mods)
                && source.equals(o.source)
                && groupingMode == o.groupingMode
                && paramOverrides.equals(o.paramOverrides);
    }
}
