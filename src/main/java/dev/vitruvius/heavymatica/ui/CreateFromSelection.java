package dev.vitruvius.heavymatica.ui;

import dev.liskov.core.SemanticColor;
import dev.liskov.ui.theme.MubWidgets;
import dev.vitruvius.compat.litematica.LitematicaSelectionBridge;
import dev.vitruvius.heavymatica.core.Box3i;
import dev.vitruvius.heavymatica.core.HeavymaticRegion;
import dev.vitruvius.heavymatica.core.HeavymaticSpec;
import dev.vitruvius.heavymatica.core.RegionRole;
import dev.vitruvius.heavymatica.manhattan.ManhattanBridge;
import dev.vitruvius.heavymatica.place.HeavymaticPlacement;
import dev.vitruvius.heavymatica.place.PlacementStore;
import dev.vitruvius.heavymatica.place.PresetLibrary;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;

/** Makes a new one-region heavymatic from a selection (Manhattan's or Litematica's), saves it and places it on it. */
public final class CreateFromSelection {
    public static final int MAX_BOXES = 4096;
    public static final int WARN_BOXES = 64;

    private CreateFromSelection() {}

    /** Manhattan's selection boxes (empty without Manhattan). */
    public static List<Box3i> manhattanBoxes() {
        return ManhattanBridge.available() ? ManhattanBridge.selection() : List.of();
    }

    /** All boxes of Litematica's current area selection (empty if Litematica is absent or nothing selected). */
    public static List<Box3i> litematicaBoxes() {
        return LitematicaSelectionBridge.selectionBoxes();
    }

    /** Asks for name and role, then saves and places. The boxes are world coordinates. */
    public static void ask(String heading, String defaultName, List<Box3i> worldBoxes) {
        if (worldBoxes.isEmpty()) {
            say("The selection is empty.");
            return;
        }
        HeavymaticWindow.openNameRoleDialog(heading, defaultName, worldBoxes.size(),
                (name, role) -> saveAndPlace(name, role, worldBoxes));
    }

    /**
     * Builds the one-region spec, shifted so its bounds start at (0,0,0) (the preset convention), saves it, and places
     * it with the origin at the boxes' min corner, so it lies exactly on the original boxes.
     */
    public static void saveAndPlace(String name, RegionRole role, List<Box3i> worldBoxes) {
        if (worldBoxes.isEmpty() || worldBoxes.size() > MAX_BOXES) {
            say("Not saved: " + worldBoxes.size() + " boxes (1 to " + MAX_BOXES + " allowed).");
            return;
        }
        Box3i bounds = worldBoxes.get(0);
        for (Box3i b : worldBoxes) bounds = bounds.union(b);
        int ox = bounds.minX(), oy = bounds.minY(), oz = bounds.minZ();
        List<Box3i> local = new ArrayList<>();
        for (Box3i b : worldBoxes) local.add(b.offset(-ox, -oy, -oz));
        HeavymaticSpec spec = new HeavymaticSpec(name, "", "",
                List.of(new HeavymaticRegion(name, role, role.defaultColor(), local)));
        PresetLibrary.save(spec);
        PlacementStore.add(HeavymaticPlacement.create(spec, name, ox, oy, oz));
        say("Saved preset '" + name + "' (" + local.size() + " boxes, " + role.name() + ") and placed it.");
    }

    /** Sends a "[Heavymatica] ..." message to chat and shows a Liskov toast if the UI host is active. */
    public static void say(String text) {
        var player = Minecraft.getInstance().player;
        if (player != null) player.sendSystemMessage(Component.literal("[Heavymatica] " + text));
        try {
            MubWidgets.ToastHost.push("Heavymatica: " + text, SemanticColor.CF);
        } catch (Throwable ignored) {
        }
    }
}
