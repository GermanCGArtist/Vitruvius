package dev.vitruvius;

import dev.liskov.core.FileTypeRegistry;
import dev.liskov.core.SemanticColor;
import dev.liskov.ui.explorer.FileActionRegistry;
import dev.liskov.ui.theme.MubWidgets;
import dev.vitruvius.editor.EditorMode;
import dev.vitruvius.editor.cam.EditorCamera;
import dev.vitruvius.editor.core.ProjectNode;
import dev.vitruvius.editor.io.ProjectLayout;
import dev.vitruvius.editor.mc.Reconciler;
import dev.vitruvius.heavymatica.render.HeavymaticRender;
import dev.vitruvius.heavymatica.ui.HeavymaticWindow;
import dev.vitruvius.heavymatica.ui.HeavymaticaUi;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;

import java.nio.file.Path;

/**
 * Vitruvius in Liskov's shared UI: an "Open in Vitruvius" action on project files in the Liskov Explorer (F8), and
 * Command Palette (Ctrl+P) entries. Needs Litematica (the editor does).
 */
public final class LiskovIntegration {
    private LiskovIntegration() {}

    public static void init() {
        dev.vitruvius.editor.ui.MenuModel.setSyncHook(dev.vitruvius.editor.sync.LiskovShare.get());
        FileActionRegistry.registerAction(new FileActionRegistry.Action(
                "vitruvius.open_project",
                "OPEN IN VITRUVIUS",
                SemanticColor.FOCUS,
                type -> type != null && FileTypeRegistry.VPROJ.id().equals(type.id()),
                path -> Minecraft.getInstance().execute(() -> openProject(path))));

        FileActionRegistry.registerAction(new FileActionRegistry.Action(
                "vitruvius.place_heavymatic",
                "PLACE IN WORLD",
                SemanticColor.CF,
                type -> type != null && FileTypeRegistry.HEAVYMATIC.id().equals(type.id()),
                path -> Minecraft.getInstance().execute(() -> placeHeavymatic(path))));

        MubWidgets.CommandPalette.register(new MubWidgets.CommandPalette.Entry(
                "vitruvius.toggle_editor", "Vitruvius: Toggle Editor Mode (F6)", "Vp", SemanticColor.FOCUS,
                () -> Minecraft.getInstance().execute(() -> EditorMode.toggle(Minecraft.getInstance()))));
        MubWidgets.CommandPalette.register(new MubWidgets.CommandPalette.Entry(
                "vitruvius.heavymatica_menu", "Vitruvius: Heavymatica Menu (H)", "Hm", SemanticColor.CF,
                () -> Minecraft.getInstance().execute(HeavymaticWindow::toggle)));
        MubWidgets.CommandPalette.register(new MubWidgets.CommandPalette.Entry(
                "vitruvius.heavymatica_outlines", "Vitruvius: Toggle Heavymatic Outlines", "Hm", SemanticColor.CF,
                () -> Minecraft.getInstance().execute(() -> {
                    boolean on = HeavymaticRender.toggleOutlines();
                    MubWidgets.ToastHost.push("Heavymatica outlines: " + (on ? "ON" : "OFF"), SemanticColor.CF);
                })));
        MubWidgets.CommandPalette.register(new MubWidgets.CommandPalette.Entry(
                "vitruvius.projects_folder", "Vitruvius: Show Projects Folder", "Vp", SemanticColor.FOCUS,
                () -> VitruviusPaths.fs().openInExplorer(ProjectLayout.projectsRoot(VitruviusPaths.schematicsDir()))));
        MubWidgets.CommandPalette.register(new MubWidgets.CommandPalette.Entry(
                "vitruvius.perf_monitor", "Vitruvius: Performance Monitor", "Pf", SemanticColor.FOCUS,
                () -> Minecraft.getInstance().execute(dev.vitruvius.perf.PerfMonitorWindow::toggle)));
    }

    private static boolean reported;

    /** Logs once that Liskov's UI host came up with Vitruvius on it, and where the files are. Client tick. */
    public static void tick(Minecraft mc) {
        if (reported || !dev.liskov.ui.host.LiskovUiHost.isInitialized()) return;
        reported = true;
        System.out.println("[Vitruvius] running on Liskov's UI host; schematics in " + VitruviusPaths.schematicsDir()
                + ", settings in " + VitruviusPaths.configDir());
    }

    /** Opens a project file (or folder) from the explorer in the editor, and switches editor mode on. Client thread. */
    static void openProject(Path path) {
        Minecraft mc = Minecraft.getInstance();
        if (!Reconciler.active()) {
            MubWidgets.ToastHost.push("Vitruvius: join a world to open a project", SemanticColor.WARN);
            return;
        }
        try {
            ProjectNode p = Reconciler.projects().open(path);
            Reconciler.projects().setActive(p.id());
            if (!EditorMode.isActive()) EditorMode.enter(mc);
            MubWidgets.ToastHost.push("Vitruvius: opened \"" + p.name() + "\"", SemanticColor.FOCUS);
        } catch (Exception e) {
            MubWidgets.ToastHost.push("Vitruvius: cannot open " + path.getFileName() + ": " + e.getMessage(), SemanticColor.DANGER);
        }
    }

    static void placeHeavymatic(Path path) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) {
            MubWidgets.ToastHost.push("Heavymatica: join a world to place a preset", SemanticColor.WARN);
            return;
        }
        try {
            BlockPos pos;
            if (EditorMode.isActive()) {
                var t = EditorCamera.get().target();
                pos = new BlockPos((int) Math.floor(t.x), (int) Math.floor(t.y), (int) Math.floor(t.z));
            } else {
                pos = mc.player.blockPosition();
            }
            HeavymaticaUi.placeFile(path, pos);
            MubWidgets.ToastHost.push("Heavymatica: placed \"" + path.getFileName() + "\"", SemanticColor.CF);
        } catch (Exception e) {
            MubWidgets.ToastHost.push("Heavymatica: cannot place " + path.getFileName() + ": " + e.getMessage(), SemanticColor.DANGER);
        }
    }
}
