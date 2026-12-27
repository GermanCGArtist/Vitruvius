package dev.vitruvius.editor.ops;

import dev.vitruvius.editor.core.Node;
import java.util.function.Consumer;

public final class EditComponents extends BaseCommand {
    private final Node owner;
    private final Consumer<Node> change;
    public EditComponents(Node owner,Consumer<Node> change){
        super("Edit components");
        this.owner=owner;
        this.change=change;
    }
    @Override protected Refusal refusal(EditContext c){return Nodes.readOnly(owner);}
    @Override protected void doApply(){remember(owner); change.accept(owner);}
}
