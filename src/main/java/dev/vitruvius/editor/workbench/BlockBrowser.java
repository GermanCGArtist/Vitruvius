package dev.vitruvius.editor.workbench;

import java.util.function.Consumer;

/** Registry-backed picker delegating to the shared {@link dev.vitruvius.editor.view.BlockSelector}. */
final class BlockBrowser {
    static final String BUTTON_LABEL = dev.vitruvius.editor.view.BlockSelector.BUTTON_LABEL;

    void draw(String state, Consumer<String> choose) {
        dev.vitruvius.editor.view.BlockSelector.SHARED.draw(state, choose);
    }
}
