package dev.vitruvius.editor;

import dev.liskov.ui.host.LiskovUiHost;
import dev.liskov.ui.host.UiLayer;
import dev.vitruvius.editor.cam.EditorCamera;
import dev.vitruvius.editor.mc.Picking;
import dev.vitruvius.editor.view.ChatWindow;
import dev.vitruvius.editor.view.ContextMenus;
import dev.vitruvius.editor.view.EditorChrome;
import dev.vitruvius.editor.view.PropertiesWindow;
import dev.vitruvius.editor.view.SceneWindow;
import dev.vitruvius.editor.view.ShapeWindow;
import dev.vitruvius.editor.view.TopViewWindow;
import dev.vitruvius.editor.view.Toasts;
import dev.vitruvius.editor.view.TransformHud;
import dev.vitruvius.editor.world.WorldOverlay;
import imgui.ImGui;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The editor's Liskov UI layer: draws the editor UI and routes input while editor mode is on.
 * <ul>
 *   <li>Drawing: a dock space over the main viewport with a transparent, pass-through central node (the game shows
 *       through and the mouse there belongs to the viewport), the Scene and Properties windows, the toolbar and
 *       status bar, context menus, toasts and the name tags of the selection.</li>
 *   <li>Mouse: always ours (so a click can never re-grab the mouse or attack), except while a screen such as chat
 *       is open and the pointer is not over an ImGui window. Presses that land on an ImGui window belong to
 *       ImGui; presses on the viewport drive picking and the {@link EditorCamera}.</li>
 *   <li>Keyboard: everything is blocked from vanilla except F1 to F12, the editor toggle, chat and command. Keys
 *       not typed into a text field run the editor shortcuts of {@link EditorSession#onKey}.</li>
 * </ul>
 */
public final class EditorInputLayer implements UiLayer {
    private static final Logger LOG = LoggerFactory.getLogger("vitruvius-editor");
    /** {@code -Dvitruvius.debugInput=true}: logs every left press and release, who took it and the selection change. */
    private static final boolean DEBUG_INPUT = Boolean.getBoolean("vitruvius.debugInput");

    private int frame;
    private boolean uiFailed;

    @Override public String id() { return "vitruvius.editor"; }
    @Override public int order() { return 100; }
    @Override public boolean visible() { return EditorMode.isActive(); }

    @Override
    public void draw() {
        EditorSession s = null;
        if (!uiFailed) {
            try {
                s = EditorSession.get();
            } catch (Throwable t) {
                uiFailed = true;
                LOG.warn("[vitruvius] editor UI disabled", t);
            }
        }
        if (s == null) {
            EditorChrome.draw(null);
            return;
        }
        long tUi = dev.vitruvius.perf.PerfMonitor.begin();
        try {
            drawUi(s);
        } catch (RuntimeException | LinkageError e) {
            uiFailed = true;
            LOG.warn("[vitruvius] editor UI failed", e);
            throw e;
        } finally {
            dev.vitruvius.perf.PerfMonitor.get().end(dev.vitruvius.perf.PerfSlot.UI_EDITOR, tUi);
        }
    }

    private void drawUi(EditorSession s) {
        s.workspaces.beforeDraw(s);
        s.updateProjectEmphasis();
        if (s.workbench.open) {
            s.workspaces.drawDockspace(s);
            s.workbench.draw(s);
            if (s.showAssets) dev.vitruvius.editor.assets.AssetBrowserWindow.draw(s);
            dev.vitruvius.editor.plan.PlanningWindow.draw(s);
            dev.vitruvius.editor.workbench.FeedbackWindow.shared().draw();
            s.workspaces.draw(s);
            EditorUiTest.frame(s);
            return;
        }
        if (EditorStressTest.ON) EditorStressTest.frame();
        Minecraft mc = Minecraft.getInstance();
        s.workspaces.drawDockspace(s);

        dev.vitruvius.editor.view.Ui.hoveredWindow = null;
        if (!s.windowsHidden) {
            String solo = s.soloWindow;                                      // Ctrl+Space: one window alone
            if (s.showScene && (solo == null || solo.equals("Scene"))) SceneWindow.draw(s);
            if (s.showProperties && (solo == null || solo.equals("Properties"))) PropertiesWindow.draw(s);
            if (s.showTopView && (solo == null || solo.equals("Top view"))) TopViewWindow.draw(s);
            if (s.showShape && (solo == null || solo.equals("Shape generator"))) ShapeWindow.draw(s);
            if (s.showChat && (solo == null || solo.equals("Chat"))) ChatWindow.draw(s);
            if (s.showAssets && (solo == null || solo.equals("Assets"))) dev.vitruvius.editor.assets.AssetBrowserWindow.draw(s);
        }
        if (s.searchOpen) dev.vitruvius.editor.view.SearchWindow.draw(s);
        dev.vitruvius.editor.plan.PlanningWindow.draw(s);
        dev.vitruvius.editor.workbench.FeedbackWindow.shared().draw();
        EditorChrome.draw(s);
        s.workspaces.draw(s);
        s.gizmo.frame(mc);
        s.boxEdit.frame(mc);
        TransformHud.draw(s);

        // viewport right click: a short RMB press opens the menu for what is under the pointer
        EditorCamera cam = EditorCamera.get();
        if (cam.consumeRightClick() && mc.gui.screen() == null && !s.curveEdit.active()) {
            if (LiskovUiHost.isKeyDown(GLFW.GLFW_KEY_LEFT_SHIFT) || LiskovUiHost.isKeyDown(GLFW.GLFW_KEY_RIGHT_SHIFT)) {
                s.cursor3d = s.surfaceBlockAtCursor();                  // Shift + right click places the 3D cursor
            } else {
                boolean hit = Picking.onRightClick(mc, cam.rightClickX(), cam.rightClickY());
                ContextMenus.openForSelection(s, !hit);
            }
        }
        if (s.addMenuRequest) {
            s.addMenuRequest = false;
            ContextMenus.openAdd(s);
        }
        dev.vitruvius.editor.assets.AssetBrowserWindow.tickDrag(s);
        dev.vitruvius.editor.workbench.AssetLibraryPanel.tickDrag(s);
        drawAssetProjectPopup(s);
        ContextMenus.draw(s);
        dev.vitruvius.editor.view.PieMenu.draw();

        if ((++frame & 1) == 0) Picking.updateHover(mc, LiskovUiHost.imguiWantsMouse() || s.gizmo.owningMouse() || s.boxEdit.owningMouse() || s.curveEdit.owningMouse() || s.handleEdit.owningMouse() || s.routePaint.owningMouse());
        WorldOverlay.drawTags();
        WorldOverlay.drawOverlapLabels();
        WorldOverlay.drawPickerHud(s);
        s.curveEdit.drawHud(s);
        s.routePaint.tickDrag(s, mc);
        s.routePaint.drawHud(s);
        s.handleEdit.drawLabels();
        Toasts.draw(s);
        s.popupOpen = ImGui.isPopupOpen("", imgui.flag.ImGuiPopupFlags.AnyPopupId | imgui.flag.ImGuiPopupFlags.AnyPopupLevel);
        EditorUiTest.frame(s);
    }

    // ------------------------------------------------------------------ keyboard

    @Override
    public boolean wantsKey(int key, int scancode, int action, int mods) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.gui.screen() != null) return LiskovUiHost.imguiWantsKeyboard();       // chat: it gets the keys
        if (LiskovUiHost.imguiWantsTextInput()) return true;                    // a text field is active
        return !EditorMode.passesToVanilla(mc, key, scancode, mods);
    }

    @Override
    public void onKey(int key, int scancode, int action, int mods) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.gui.screen() != null || mc.player == null) return;
        if (action == GLFW.GLFW_RELEASE) {
            dev.vitruvius.editor.view.PieMenu.onKeyRelease(key);             // hold, point, let go
            return;
        }
        if (dev.vitruvius.editor.view.PieMenu.isOpen()) {                     // a pie owns the keys: Esc closes it
            if (action == GLFW.GLFW_PRESS && key == GLFW.GLFW_KEY_ESCAPE) dev.vitruvius.editor.view.PieMenu.close();
            return;
        }
        boolean repeatKey = action == GLFW.GLFW_REPEAT && (key == GLFW.GLFW_KEY_BACKSPACE
                || key == GLFW.GLFW_KEY_PAGE_UP || key == GLFW.GLFW_KEY_PAGE_DOWN
                || key == GLFW.GLFW_KEY_LEFT_BRACKET || key == GLFW.GLFW_KEY_RIGHT_BRACKET);
        if (action != GLFW.GLFW_PRESS && !repeatKey) return;   // Backspace repeats in typed transform; layer keys repeat while held
        if (LiskovUiHost.imguiWantsTextInput()) {                               // typing in a field: no shortcut fires
            if (action == GLFW.GLFW_PRESS && (mods & GLFW.GLFW_MOD_SUPER) != 0 && (mods & GLFW.GLFW_MOD_CONTROL) == 0) {
                try {
                    EditorSession s = EditorSession.get();
                    if (s != null && s.workbench.open) s.workbench.onPythonSuperKey(key);
                } catch (Throwable ignored) {}
            }
            return;
        }
        if (EditorCamera.get().isNavigating()) return;                    // camera navigation keys only
        EditorSession s = null;
        try {
            s = EditorSession.get();
        } catch (Throwable ignored) {
            // no session: no shortcuts
        }
        if (s != null && s.workbench.open) { s.workbench.key(s, key, mods, EditorKeys.lookup()); return; }
        int chatKey = s == null ? 0 : EditorMode.chatKeyKind(mc, scancode);
        if (chatKey != 0) {                                               // T and / open the chat window, not the vanilla chat screen
            ChatWindow.open(s, chatKey == 2);
            return;
        }
        if (EditorMode.passesToVanilla(mc, key, scancode, mods)) return;  // F-keys, the toggle
        if (s == null) {
            if (key == GLFW.GLFW_KEY_F || key == GLFW.GLFW_KEY_KP_DECIMAL) EditorCamera.get().frame(mc.player.getBoundingBox());
            return;
        }
        if (s.popupOpen) return;                                          // menus own arrows, Enter and Esc
        if (s.blockSampleCallback != null && key == GLFW.GLFW_KEY_ESCAPE) {
            s.cancelBlockSample();
            return;
        }
        if (s.assetPointOwner != null && key == GLFW.GLFW_KEY_ESCAPE) {
            s.assetPointOwner = null;
            s.assetPointControl = null;
            return;
        }
        if (s.curveEdit.onKey(s, key, mods)) return;
        if (s.routePaint.onKey(s, key, mods)) return;
        boolean layerRepeat = key == GLFW.GLFW_KEY_PAGE_UP || key == GLFW.GLFW_KEY_PAGE_DOWN
                || key == GLFW.GLFW_KEY_LEFT_BRACKET || key == GLFW.GLFW_KEY_RIGHT_BRACKET;
        if (action == GLFW.GLFW_REPEAT && !s.gizmo.typedActive() && !s.boxEdit.typedActive() && !s.curveEdit.typedActive() && !layerRepeat) return;
        if (!s.libraryPlacementKey(key)) s.onKey(key, mods);
    }

    // ------------------------------------------------------------------ mouse

    /**
     * Keeps the mouse free while editor mode is on: Liskov then cancels {@code MouseHandler.grabMouse()} (closing chat,
     * regaining window focus) and player turning. {@link EditorMode#exit} clears the flag first, so its own grab goes through.
     */
    @Override
    public boolean blocksMouseGrab() {
        return EditorMode.isActive();
    }

    @Override
    public boolean wantsMouse() {
        // with chat open the mouse belongs to chat, unless the pointer is over an editor window
        return Minecraft.getInstance().gui.screen() == null || LiskovUiHost.imguiWantsMouse();
    }

    @Override
    public void onMouseButton(int button, int action, int mods) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.gui.screen() != null && action == GLFW.GLFW_PRESS) return;
        boolean overUi = LiskovUiHost.imguiWantsMouse();
        EditorSession s = null;
        try {
            s = EditorSession.get();
        } catch (Throwable ignored) {
            // no session: plain navigation only
        }
        if (s != null && s.workbench.open) return;
        if (dev.vitruvius.editor.view.PieMenu.isOpen()) {                     // a pie takes every click
            if (action == GLFW.GLFW_PRESS) {
                if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) dev.vitruvius.editor.view.PieMenu.onLeftPress();
                else dev.vitruvius.editor.view.PieMenu.close();
            }
            return;
        }
        if (s != null && !overUi && !EditorCamera.get().isNavigating()) {
            if (s.routePaint.active && s.routePaint.onMouseButton(s, mc, button, action)) {
                Picking.cancelPress();
                return;
            }
            if (s.curveEdit.active() && s.curveEdit.onMouseButton(s, mc, button, action)) {
                Picking.cancelPress();
                return;
            }
            if (s.handleEdit.onMouseButton(s, mc, button, action)) {
                Picking.cancelPress();
                return;
            }
        }
        if (s != null && !overUi && action == GLFW.GLFW_PRESS && !EditorCamera.get().isNavigating()) {
            if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && s.blockSampleCallback != null) {
                Picking.cancelPress();
                s.sampleBlockAtCursor();
                return;
            }
            if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && s.libraryAssetToPlace != null) {
                Picking.cancelPress();
                s.confirmLibraryPlacement();
                return;
            }
            if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && s.assetPointOwner != null) {
                Picking.cancelPress();
                s.pickAssetPoint();
                return;
            }
            if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && s.assetToPlace != null) {
                Picking.cancelPress();
                var definition = s.assetToPlace;
                var at = s.surfaceBlockAtCursor();
                var transform = s.activePlacementTransform(at);
                if (s.placeAsset(definition, at, transform)) {
                    s.assetToPlace = null;
                    s.resetPlacementTransform();
                } else if (s.scene().activeProject() == null) {
                    s.needProjectForAssetPopup = true;
                }
                return;
            }
            if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT && (s.blockSampleCallback != null || s.assetPointOwner != null || s.hasActivePlacement())) {
                s.cancelBlockSample();
                s.assetPointOwner = null;
                s.assetPointControl = null;
                s.assetToPlace = null;
                s.libraryAssetToPlace = null;
                s.needProjectForAssetPopup = false;
                dev.vitruvius.editor.workbench.AssetLibraryPanel.cancelDrag();
                dev.vitruvius.editor.assets.AssetBrowserWindow.cancelDrag();
                s.resetPlacementTransform();
                return;
            }
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            Object before = DEBUG_INPUT && s != null ? s.selection.ids() : null;
            String route;
            if (action == GLFW.GLFW_PRESS) {
                route = overUi ? "imgui" : EditorCamera.get().isNavigating() ? "camera" : null;
                if (route == null) {
                    if (s != null && s.boxEdit.onLeftPress(mc)) {
                        route = "boxEdit";                                  // edit mode grabbed a side of a box
                    } else if (s == null || s.boxEdit.active() || !s.gizmo.onLeftPress(mc)) {           // the gizmo, the ring and box select come first
                        Picking.onLeftPress(mc);
                        if (s != null) s.gizmo.onEmptyPress(mc);
                        route = "picking";
                    } else route = "gizmo";
                }
            } else if (action == GLFW.GLFW_RELEASE) {
                if (s != null && s.boxEdit.onLeftRelease()) {
                    Picking.cancelPress();
                    route = "boxEdit";
                } else if (s != null && s.gizmo.onLeftRelease(mc, mods)) {
                    Picking.cancelPress();
                    route = "gizmo";
                } else {
                    Picking.onLeftRelease(mc, mods);
                    route = "picking";
                }
            } else route = "other";
            if (DEBUG_INPUT && s != null) {
                LOG.info("[vitruvius] LMB {} overUi={} route={} selection {} -> {}", action == GLFW.GLFW_PRESS ? "press" : "release",
                        overUi, route, before, s.selection.ids());
            }
        } else if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT && action == GLFW.GLFW_PRESS && s != null && (s.boxEdit.onRightPress() || s.gizmo.onRightPress())) {
            return;                                                         // a right click cancels the gesture and never starts a fly
        }
        EditorCamera.get().onMouseButton(mc, button, action, overUi);
    }

    @Override
    public void onMouseMove(double x, double y) {
        EditorCamera.get().onMouseMove(Minecraft.getInstance(), x, y);
    }

    private static final imgui.type.ImString NEW_ASSET_PROJECT = new imgui.type.ImString("New project", 64);

    private static void drawAssetProjectPopup(EditorSession s) {
        if (s.needProjectForAssetPopup) {
            NEW_ASSET_PROJECT.set("New project");
            ImGui.openPopup("Create project to place##asset");
            s.needProjectForAssetPopup = false;
        }
        if (ImGui.beginPopupModal("Create project to place##asset", imgui.flag.ImGuiWindowFlags.AlwaysAutoResize)) {
            ImGui.textWrapped("Create a project for this linked assembly?");
            ImGui.setNextItemWidth(240f);
            ImGui.inputText("Project name##asset-proj", NEW_ASSET_PROJECT);
            if (ImGui.button("Create & place")) {
                s.createProjectAndPlaceAsset(NEW_ASSET_PROJECT.get());
                ImGui.closeCurrentPopup();
            }
            ImGui.sameLine();
            if (ImGui.button("Cancel")) {
                ImGui.closeCurrentPopup();
            }
            ImGui.endPopup();
        }
    }

    @Override
    public void onScroll(double dx, double dy) {
        try {
            EditorSession fs = EditorSession.get();                               // the workbench viewport flies: the wheel sets its speed
            if (fs != null && fs.workbench.flyScroll(dy)) return;
        } catch (Throwable ignored) {
            // no session (Litematica missing)
        }
        if (LiskovUiHost.imguiWantsMouse()) return;                              // over a window: it scrolls
        Minecraft mc = Minecraft.getInstance();
        if (mc.gui.screen() != null) return;
        try {
            EditorSession cs = EditorSession.get();
            if (dy != 0 && cs != null && cs.curveEdit.onScroll(dy)) return;
        } catch (Throwable ignored) {}
        if (dy != 0 && (LiskovUiHost.isKeyDown(GLFW.GLFW_KEY_LEFT_CONTROL) || LiskovUiHost.isKeyDown(GLFW.GLFW_KEY_RIGHT_CONTROL))
                && !EditorCamera.get().isNavigating()) {
            EditorSession s = EditorSession.get();                                // Ctrl + wheel: Litematica's layers
            if (s != null) {
                s.stepLayers(dy > 0 ? 1 : -1);
                return;
            }
        }
        EditorCamera.get().onScroll(mc, dy);
    }
}
