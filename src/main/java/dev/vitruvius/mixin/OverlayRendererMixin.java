package dev.vitruvius.mixin;

import com.google.common.collect.ImmutableMap;
import dev.vitruvius.editor.mc.ManagedPlacements;
import fi.dy.masa.litematica.render.OverlayRenderer;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacement;
import fi.dy.masa.litematica.selection.Box;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;

/**
 * Litematica keeps the placements whose boxes it draws in a map that {@code updatePlacementCache} fills; the ones
 * Vitruvius manages are taken out again (see {@link ManagedPlacements}), so their outlines are not drawn every frame.
 */
@Mixin(value = OverlayRenderer.class, remap = false)
public abstract class OverlayRendererMixin {
    @Shadow @Final private Map<SchematicPlacement, ImmutableMap<String, Box>> placements;

    @Inject(method = "updatePlacementCache", at = @At("TAIL"))
    private void vitruvius$skipManagedBoxes(CallbackInfo ci) {
        placements.keySet().removeIf(ManagedPlacements::hides);
    }
}
