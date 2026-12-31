package dev.vitruvius.editor.workbench;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.vitruvius.VitruviusPaths;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiMouseButton;
import imgui.type.ImString;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Lightweight ImGui screenshot annotation modal: draw arrows, rectangles, freehand strokes,
 * and numbered comment pins on an in-game or Workbench screenshot, then save a
 * {@link FeedbackBundle} and copy a ready-to-paste Markdown prompt for Antigravity (agy),
 * Codex, or Claude Code.
 */
public final class FeedbackWindow {
    public enum Tool { ARROW, RECT, PEN, PIN }

    private static final int[] PALETTE = { 0xFFF04E4E, 0xFFFFE066, 0xFF4DE8F0, 0xFF5BD66F };
    private static final String[] PALETTE_NAMES = { "Red", "Yellow", "Cyan", "Green" };

    private boolean open;
    private byte[] rawPng;
    private int imageW = 1280, imageH = 720;
    private FeedbackBundle.Context context = FeedbackBundle.Context.empty();
    private final List<FeedbackBundle.Stroke> strokes = new ArrayList<>();
    private final List<FeedbackBundle.Pin> pins = new ArrayList<>();
    private final List<ImString> pinComments = new ArrayList<>();
    private final ImString summary = new ImString(512);
    private Tool tool = Tool.ARROW;
    private int colorIndex = 0;
    private float thickness = 3.0f;
    private final List<float[]> activePoints = new ArrayList<>();
    private boolean dragging;
    private String status = "";

    private static final FeedbackWindow SHARED = new FeedbackWindow();
    public static FeedbackWindow shared() { return SHARED; }

    public boolean isOpen() { return open; }

    /** Default root directory where feedback bundles are stored. */
    public static Path defaultFeedbackRoot() {
        return VitruviusPaths.configDir().resolve("feedback");
    }

    /** Captures the current in-game main render target and opens the annotation modal. */
    public void captureGameAndOpen(String assetPath, String placementId, Map<String, String> overrides) {
        Minecraft mc = Minecraft.getInstance();
        RenderSystem.assertOnRenderThread();
        var target = mc.gameRenderer.mainRenderTarget();
        int w = target.width, h = target.height;
        FeedbackBundle.Context ctx = buildWorldContext(mc, assetPath, placementId, overrides);
        Screenshot.takeScreenshot(target, image -> {
            try (image) {
                byte[] png = PreviewImage.png(image.getPixels(), image.getWidth(), image.getHeight());
                mc.execute(() -> openWith(png, image.getWidth(), image.getHeight(), ctx));
            } catch (Throwable ex) {
                mc.execute(() -> status = "Capture failed: " + ex.getMessage());
            }
        });
    }

    /** Opens the annotation modal with an already-captured PNG byte array. */
    public void openWith(byte[] png, int width, int height, FeedbackBundle.Context ctx) {
        this.rawPng = png;
        this.imageW = Math.max(1, width);
        this.imageH = Math.max(1, height);
        this.context = ctx == null ? FeedbackBundle.Context.empty() : ctx;
        this.strokes.clear();
        this.pins.clear();
        this.pinComments.clear();
        this.activePoints.clear();
        this.summary.set("");
        this.status = "";
        this.dragging = false;
        this.open = true;
    }

    /** Draws the ImGui annotation window if open. Call from the active UI frame. */
    public void draw() {
        if (!open) return;
        ImGui.setNextWindowSize(880, 620, ImGuiCond.FirstUseEver);
        if (!ImGui.begin("Screenshot Feedback -> LLM Prompt", ImGui.getStateStorage().getBool(0) ? null : null)) {
            ImGui.end();
            return;
        }

        // Toolbar
        if (ImGui.radioButton("Arrow", tool == Tool.ARROW)) tool = Tool.ARROW;
        ImGui.sameLine();
        if (ImGui.radioButton("Box", tool == Tool.RECT)) tool = Tool.RECT;
        ImGui.sameLine();
        if (ImGui.radioButton("Pen", tool == Tool.PEN)) tool = Tool.PEN;
        ImGui.sameLine();
        if (ImGui.radioButton("Pin", tool == Tool.PIN)) tool = Tool.PIN;
        ImGui.sameLine();
        ImGui.text("| Color:");
        for (int i = 0; i < PALETTE.length; i++) {
            ImGui.sameLine();
            if (ImGui.radioButton(PALETTE_NAMES[i], colorIndex == i)) colorIndex = i;
        }
        ImGui.sameLine();
        if (ImGui.button("Undo")) undoLast();
        ImGui.sameLine();
        if (ImGui.button("Clear")) {
            strokes.clear();
            pins.clear();
            pinComments.clear();
            activePoints.clear();
        }
        ImGui.sameLine();
        if (ImGui.button("Close")) {
            open = false;
            ImGui.end();
            return;
        }

        ImGui.inputTextWithHint("##summary", "Overall note (e.g. 'Fix SW gore retaining wall profile and dark pavement')", summary);

        // Canvas placeholder + vector preview overlay (normalized [0..1] coords)
        float availW = Math.max(240, ImGui.getContentRegionAvailX() - 260);
        float aspect = (float) imageH / (float) imageW;
        float canvasW = availW;
        float canvasH = Math.min(Math.max(180, ImGui.getContentRegionAvailY() - 60), canvasW * aspect);
        float cx = ImGui.getCursorScreenPosX();
        float cy = ImGui.getCursorScreenPosY();

        ImGui.invisibleButton("feedback_canvas", canvasW, canvasH);
        boolean hovered = ImGui.isItemHovered();
        ImDrawList dl = ImGui.getWindowDrawList();
        dl.addRectFilled(cx, cy, cx + canvasW, cy + canvasH, toImGuiColor(0xFF181C22));
        dl.addRect(cx, cy, cx + canvasW, cy + canvasH, toImGuiColor(0xFF404A56));
        dl.addText(cx + 12, cy + 12, toImGuiColor(0xFF9AA4B2),
                "Captured " + imageW + "x" + imageH + " — draw annotations here (saved on annotated.png)");

        handleCanvasInput(hovered, cx, cy, canvasW, canvasH);
        drawOverlay(dl, cx, cy, canvasW, canvasH);

        // Right column: pinned callouts list + export button
        ImGui.sameLine();
        ImGui.beginChild("feedback_pins", 250, canvasH, true);
        ImGui.text("Pinned Callouts (" + pins.size() + ")");
        ImGui.separator();
        for (int i = 0; i < pins.size(); i++) {
            FeedbackBundle.Pin p = pins.get(i);
            ImGui.text("#" + p.number() + (p.blockPos() != null
                    ? " (" + p.blockPos()[0] + "," + p.blockPos()[1] + "," + p.blockPos()[2] + ")"
                    : ""));
            ImGui.setNextItemWidth(-1);
            ImGui.inputTextWithHint("##pin_" + i, "Comment for pin #" + p.number(), pinComments.get(i));
        }
        ImGui.endChild();

        ImGui.pushStyleColor(ImGuiCol.Button, toImGuiColor(0xFF2B6CB0));
        if (ImGui.button("Save & Copy Prompt for LLM")) {
            saveAndCopy();
        }
        ImGui.popStyleColor();
        if (!status.isBlank()) {
            ImGui.sameLine();
            ImGui.text(status);
        }

        ImGui.end();
    }

    private void handleCanvasInput(boolean hovered, float cx, float cy, float cw, float ch) {
        if (!hovered && !dragging) return;
        float nx = Math.max(0f, Math.min(1f, (ImGui.getMousePosX() - cx) / cw));
        float ny = Math.max(0f, Math.min(1f, (ImGui.getMousePosY() - cy) / ch));

        if (tool == Tool.PIN) {
            if (hovered && ImGui.isMouseClicked(ImGuiMouseButton.Left)) {
                int num = pins.size() + 1;
                pins.add(new FeedbackBundle.Pin(num, nx, ny, "", null, null));
                pinComments.add(new ImString(256));
            }
            return;
        }

        if (hovered && ImGui.isMouseClicked(ImGuiMouseButton.Left)) {
            dragging = true;
            activePoints.clear();
            activePoints.add(new float[]{ nx, ny });
        }
        if (dragging && ImGui.isMouseDown(ImGuiMouseButton.Left)) {
            if (tool == Tool.PEN) {
                float[] last = activePoints.getLast();
                if (Math.hypot(nx - last[0], ny - last[1]) > 0.004) {
                    activePoints.add(new float[]{ nx, ny });
                }
            } else {
                if (activePoints.size() == 1) activePoints.add(new float[]{ nx, ny });
                else activePoints.set(1, new float[]{ nx, ny });
            }
        }
        if (dragging && ImGui.isMouseReleased(ImGuiMouseButton.Left)) {
            dragging = false;
            if (activePoints.size() >= 2) {
                String kind = switch (tool) {
                    case ARROW -> "arrow";
                    case RECT -> "rect";
                    default -> "pen";
                };
                strokes.add(new FeedbackBundle.Stroke(kind, PALETTE[colorIndex], thickness, new ArrayList<>(activePoints)));
            }
            activePoints.clear();
        }
    }

    private void drawOverlay(ImDrawList dl, float cx, float cy, float cw, float ch) {
        for (FeedbackBundle.Stroke s : strokes) {
            drawStroke(dl, s.kind(), toImGuiColor(s.argb()), s.thickness(), s.points(), cx, cy, cw, ch);
        }
        if (dragging && activePoints.size() >= 2) {
            String kind = switch (tool) { case ARROW -> "arrow"; case RECT -> "rect"; default -> "pen"; };
            drawStroke(dl, kind, toImGuiColor(PALETTE[colorIndex]), thickness, activePoints, cx, cy, cw, ch);
        }
        for (FeedbackBundle.Pin p : pins) {
            float px = cx + p.nx() * cw;
            float py = cy + p.ny() * ch;
            dl.addCircleFilled(px, py, 11f, toImGuiColor(0xEBF04E4E));
            dl.addCircle(px, py, 11f, toImGuiColor(0xFFFFFFFF), 16, 1.5f);
            dl.addText(px - 3.5f, py - 7f, toImGuiColor(0xFFFFFFFF), Integer.toString(p.number()));
        }
    }

    private static void drawStroke(ImDrawList dl, String kind, int col, float thick, List<float[]> pts,
                                   float cx, float cy, float cw, float ch) {
        if (pts.size() < 2) return;
        if ("rect".equals(kind)) {
            float[] a = pts.getFirst(), b = pts.getLast();
            dl.addRect(cx + Math.min(a[0], b[0]) * cw, cy + Math.min(a[1], b[1]) * ch,
                    cx + Math.max(a[0], b[0]) * cw, cy + Math.max(a[1], b[1]) * ch, col, 0f, 0, thick);
        } else if ("arrow".equals(kind)) {
            float[] a = pts.getFirst(), b = pts.getLast();
            float x1 = cx + a[0] * cw, y1 = cy + a[1] * ch;
            float x2 = cx + b[0] * cw, y2 = cy + b[1] * ch;
            dl.addLine(x1, y1, x2, y2, col, thick);
            double ang = Math.atan2(y2 - y1, x2 - x1);
            float head = Math.max(10f, thick * 4f);
            dl.addLine(x2, y2, (float) (x2 - head * Math.cos(ang - Math.PI / 6)), (float) (y2 - head * Math.sin(ang - Math.PI / 6)), col, thick);
            dl.addLine(x2, y2, (float) (x2 - head * Math.cos(ang + Math.PI / 6)), (float) (y2 - head * Math.sin(ang + Math.PI / 6)), col, thick);
        } else {
            for (int i = 1; i < pts.size(); i++) {
                float[] a = pts.get(i - 1), b = pts.get(i);
                dl.addLine(cx + a[0] * cw, cy + a[1] * ch, cx + b[0] * cw, cy + b[1] * ch, col, thick);
            }
        }
    }

    private void undoLast() {
        if (tool == Tool.PIN && !pins.isEmpty()) {
            pins.removeLast();
            pinComments.removeLast();
        } else if (!strokes.isEmpty()) {
            strokes.removeLast();
        } else if (!pins.isEmpty()) {
            pins.removeLast();
            pinComments.removeLast();
        }
    }

    private void saveAndCopy() {
        if (rawPng == null || rawPng.length == 0) {
            status = "No screenshot loaded.";
            return;
        }
        List<FeedbackBundle.Pin> finalPins = new ArrayList<>();
        for (int i = 0; i < pins.size(); i++) {
            FeedbackBundle.Pin p = pins.get(i);
            finalPins.add(new FeedbackBundle.Pin(p.number(), p.nx(), p.ny(), pinComments.get(i).get(), p.blockPos(), p.blockState()));
        }
        try {
            FeedbackBundle.Saved saved = FeedbackBundle.save(
                    defaultFeedbackRoot(), rawPng, null, summary.get(), context, finalPins, strokes);
            ImGui.setClipboardText(saved.promptText());
            status = "Copied! Saved to " + saved.dir().getFileName();
        } catch (Exception ex) {
            status = "Save failed: " + ex.getMessage();
        }
    }

    private static FeedbackBundle.Context buildWorldContext(Minecraft mc, String assetPath, String placementId, Map<String, String> overrides) {
        double[] camPos = null;
        float yaw = 0f, pitch = 0f;
        String dim = mc.level != null ? mc.level.dimension().identifier().toString() : null;
        if (mc.gameRenderer != null && mc.gameRenderer.mainCamera() != null) {
            var pos = mc.gameRenderer.mainCamera().position();
            camPos = new double[]{ pos.x, pos.y, pos.z };
            yaw = mc.gameRenderer.mainCamera().yRot();
            pitch = mc.gameRenderer.mainCamera().xRot();
        }
        List<String> nearby = new ArrayList<>();
        HitResult hit = mc.hitResult;
        if (hit instanceof BlockHitResult bhr && mc.level != null) {
            var bp = bhr.getBlockPos();
            var st = mc.level.getBlockState(bp);
            nearby.add("Crosshair block: (" + bp.getX() + ", " + bp.getY() + ", " + bp.getZ() + ") " + st.toString());
        }
        return new FeedbackBundle.Context(assetPath, placementId, dim, camPos, yaw, pitch,
                mc.options != null ? mc.options.fov().get() : 70f, overrides, nearby);
    }

    /** Converts 0xAARRGGBB to ImGui packed ABGR color. */
    private static int toImGuiColor(int argb) {
        int a = (argb >>> 24) & 0xFF;
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        return (a << 24) | (b << 16) | (g << 8) | r;
    }
}
