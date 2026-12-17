package dev.vitruvius.editor.mixin;

import dev.vitruvius.editor.EditorMode;
import dev.vitruvius.editor.EditorSession;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Lets the Workbench use the full screen while Neurath spectating stays active. */
@Pseudo
@Mixin(targets = "dev.neurath.client.ui.SpectateHudPillLayer", remap = false)
public abstract class NeurathSpectateHudMixin {
    @Inject(method = "visible", at = @At("HEAD"), cancellable = true, require = 0)
    private void vitruvius$hideDuringWorkbench(CallbackInfoReturnable<Boolean> cir) {
        if (!EditorMode.isActive()) return;
        EditorSession session = EditorSession.get();
        if (session != null && session.workbench.open) cir.setReturnValue(false);
    }
}
