package dev.vitruvius.heavymatica.ui;

import com.mojang.blaze3d.platform.InputConstants;
import dev.vitruvius.api.SceneObjectView;
import dev.vitruvius.api.VitruviusApi;
import dev.vitruvius.editor.EditorMode;
import dev.vitruvius.heavymatica.core.Box3i;
import dev.vitruvius.heavymatica.core.HeavymaticJson;
import dev.vitruvius.heavymatica.core.HeavymaticSpec;
import dev.vitruvius.heavymatica.export.FolderExport;
import dev.vitruvius.heavymatica.place.CutawayMode;
import dev.vitruvius.heavymatica.place.HeavymaticPlacement;
import dev.vitruvius.heavymatica.place.PlacementStore;
import dev.vitruvius.heavymatica.render.HeavymaticRender;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;

/** Registers Heavymatica object types, asset type, shape output, selection actions, and keybindings. */
public final class HeavymaticaUi {
    private static final double NEAR = 16.0;

    private static KeyMapping openKey;
    private static KeyMapping cutawayKey;
    private static KeyMapping toggleOutlinesKey;
    private static boolean initialized;

    private HeavymaticaUi() {}

    public static void init() {
        if (initialized) return;
        initialized = true;

        VitruviusApi.registerFolderAction("Export",
                "Scans every heavymatic in this folder and its subfolders and copies one text for Manhattan / an LLM.",
                FolderExport::run);
        VitruviusApi.registerAssetType(".heavymatic", "heavymatic", HeavymaticaUi::placeFile);
        VitruviusApi.registerObjectType(new HeavymaticObjectType(HeavymaticObjectType.ID));
        VitruviusApi.registerObjectType(new HeavymaticObjectType(HeavymaticObjectType.LEGACY_REF));
        VitruviusApi.registerShapeOutput(new ShapeOutputImpl());
        VitruviusApi.registerSelectionAction(HeavymaticObjectType.ID,
                "Export heavymatics (Manhattan / LLM text)",
                "Scans every heavymatic in the selection, array copies included, and exports text for Manhattan / an LLM.",
                HeavymaticObjectType::exportViews);
        VitruviusApi.registerSelectionAction(HeavymaticObjectType.LEGACY_REF,
                "Export heavymatics (Manhattan / LLM text)",
                "Scans every heavymatic in the selection, array copies included, and exports text for Manhattan / an LLM.",
                HeavymaticObjectType::exportViews);

        openKey = KeyMappingHelper.registerKeyMapping(
                new KeyMapping("key.vitruvius.heavymatica.open", InputConstants.KEY_H, EditorMode.CATEGORY));
        cutawayKey = KeyMappingHelper.registerKeyMapping(
                new KeyMapping("key.vitruvius.heavymatica.cycle_cutaway", InputConstants.UNKNOWN.getValue(), EditorMode.CATEGORY));
        toggleOutlinesKey = KeyMappingHelper.registerKeyMapping(
                new KeyMapping("key.vitruvius.heavymatica.toggle_outlines", InputConstants.UNKNOWN.getValue(), EditorMode.CATEGORY));

        ClientTickEvents.END_CLIENT_TICK.register(HeavymaticaUi::tick);
        int[] counter = {0};
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (++counter[0] % 4 == 0) ProxySync.tick();
        });
    }

    /** Places a {@code .heavymatic} file from the schematics/presets folder with its corner at {@code at}. */
    public static void placeFile(Path file, BlockPos at) {
        try {
            HeavymaticSpec spec = HeavymaticJson.read(Files.readString(file, StandardCharsets.UTF_8));
            String n = file.getFileName().toString();
            String name = n.endsWith(".heavymatic") ? n.substring(0, n.length() - ".heavymatic".length()) : n;
            PlacementStore.add(HeavymaticPlacement.create(spec, name, at.getX(), at.getY(), at.getZ()));
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    private static void tick(Minecraft mc) {
        while (openKey.consumeClick()) {
            // In F6 Editor Mode, H is Blender's Hide shortcut; do not steal it here.
            if (mc.player != null && mc.gui.screen() == null && !EditorMode.isActive()) {
                HeavymaticWindow.toggleQuick();
            }
        }
        while (cutawayKey.consumeClick()) {
            if (mc.player != null) cycleCutaway(mc);
        }
        while (toggleOutlinesKey.consumeClick()) {
            if (mc.player != null) {
                boolean on = HeavymaticRender.toggleOutlines();
                CreateFromSelection.say("Outlines " + (on ? "ON" : "OFF"));
            }
        }
    }

    /** Cycles the cutaway of selected editor heavymatics, else of the nearest placement within 16 blocks. */
    private static void cycleCutaway(Minecraft mc) {
        Set<HeavymaticPlacement> targets = new LinkedHashSet<>();
        if (EditorMode.isActive()) {
            for (String type : new String[] {HeavymaticObjectType.ID, HeavymaticObjectType.LEGACY_REF}) {
                for (SceneObjectView v : VitruviusApi.selectedObjectsOfType(type)) {
                    HeavymaticObjectType.placementOf(v.data()).ifPresent(targets::add);
                }
            }
        }

        if (targets.isEmpty()) {
            double px = mc.player.getX(), py = mc.player.getY(), pz = mc.player.getZ();
            double best = NEAR;
            HeavymaticPlacement nearest = null;
            for (HeavymaticPlacement p : PlacementStore.all()) {
                double d;
                try {
                    d = distance(p.worldBounds(), px, py, pz);
                } catch (RuntimeException e) {
                    continue;
                }
                if (d <= best) {
                    best = d;
                    nearest = p;
                }
            }
            if (nearest != null) targets.add(nearest);
        }
        if (targets.isEmpty()) {
            CreateFromSelection.say("No heavymatic selected or within " + (int) NEAR + " blocks.");
            return;
        }
        for (HeavymaticPlacement p : targets) {
            CutawayMode next = p.cutaway().next();
            p.setCutaway(next);
            CreateFromSelection.say(p.presetName() + ": cutaway " + next.label());
        }
    }

    private static double distance(Box3i b, double x, double y, double z) {
        double dx = Math.max(Math.max(b.minX() - x, 0), x - (b.maxX() + 1));
        double dy = Math.max(Math.max(b.minY() - y, 0), y - (b.maxY() + 1));
        double dz = Math.max(Math.max(b.minZ() - z, 0), z - (b.maxZ() + 1));
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
