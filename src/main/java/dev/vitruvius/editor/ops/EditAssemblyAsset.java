package dev.vitruvius.editor.ops;

import com.google.gson.JsonElement;
import dev.vitruvius.editor.core.AssemblyNode;

import java.util.Map;
import java.util.UUID;

/** Changes a linked assembly's pinned definition or its instance controls. */
public final class EditAssemblyAsset extends BaseCommand {
    private final UUID id;
    private final AssemblyNode.Link source;
    private Map<String, JsonElement> controls;

    public EditAssemblyAsset(AssemblyNode assembly, AssemblyNode.Link source, Map<String, JsonElement> controls) {
        super(source.equals(assembly.source()) ? "Edit asset controls" : "Update asset");
        id = assembly.id();
        this.source = source;
        this.controls = Map.copyOf(controls);
    }

    @Override
    protected Refusal refusal(EditContext c) {
        var node = c.scene().byId(id);
        if (!(node instanceof AssemblyNode assembly) || !assembly.isLinked()) return new Refusal("Asset instance is missing");
        return Nodes.readOnly(node);
    }

    @Override
    protected void doApply() {
        var assembly = (AssemblyNode) ctx.scene().byId(id);
        remember(assembly);
        assembly.setSource(source);
        assembly.setParamOverrides(controls);
    }

    @Override
    public boolean mergeWith(Command next) {
        if (next instanceof EditAssemblyAsset edit && id.equals(edit.id) && source.equals(edit.source)
                && label().equals("Edit asset controls") && edit.label().equals(label())) {
            controls = edit.controls;
            return true;
        }
        return false;
    }
}
