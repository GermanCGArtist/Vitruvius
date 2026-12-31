package dev.vitruvius.editor.view;

import dev.liskov.ui.theme.MubTheme;
import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.workbench.BlockModelIcon;
import dev.vitruvius.shape.mc.BlockParsing;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.ImGuiListClipper;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiInputTextFlags;
import imgui.flag.ImGuiKey;
import imgui.flag.ImGuiStyleVar;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImString;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.Property;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Shared registry-backed block selector with 3D isometric thumbnails, inline autocomplete,
 * interactive block-state property editor, main-hand grab, viewport eyedropper, recents/favorites,
 * wildcard/#tag filtering, and fail-fast cached validation (invalid text never triggers eval lag).
 */
public final class BlockSelector {
    public static final BlockSelector SHARED = new BlockSelector();
    public static final String BUTTON_LABEL = "Browse…";
    private static final long DEBOUNCE_NANOS = TimeUnit.MILLISECONDS.toNanos(160);

    public record Options(
            boolean allowEmpty,
            boolean allowWildcard,
            boolean allowWeighted,
            boolean allowEyedropper,
            boolean allowHand,
            boolean showProperties,
            boolean appendMode,
            String hint
    ) {
        public static final Options SINGLE = new Options(false, false, false, true, true, true, false, "minecraft:stone");
        public static final Options OPTIONAL_SINGLE = new Options(true, false, false, true, true, true, false, "any block");
        public static final Options OPTIONAL_KEEP = new Options(true, false, false, true, true, true, false, "keep");
        public static final Options PATTERN = new Options(true, true, false, true, true, false, true, "dirt, *_log, oak_log[axis=y]");
        public static final Options WEIGHTED = new Options(true, false, true, true, true, false, true, "60%stone_bricks,30%mossy_stone_bricks");
    }

    private static final class FieldState {
        final ImString buffer = new ImString(512);
        String lastExternal = "";
        String lastValidated = null;
        String error = null;
        boolean dirty = false;
        long lastEditNanos = 0L;
        int acIndex = 0;
        boolean acDismissed = false;
        boolean focusAfterPick = false;
        List<BlockCatalog.Entry> suggestions = List.of();
        String suggestionQuery = null;
    }

    private final BlockModelIcon icons = new BlockModelIcon();
    private final Map<String, FieldState> fields = new HashMap<>();
    private final ImString search = new ImString(128);
    private BlockCatalog.Category category = BlockCatalog.Category.ALL;
    private boolean gridMode = true;
    private boolean compactProps = true;
    private boolean prefsLoaded = false;
    private List<BlockCatalog.Entry> matches = List.of();
    private String lastFilterKey = null;
    private String activePopupId = null;
    private String popupDraft = "";
    private BlockState popupState = null;

    public BlockSelector() {}

    /**
     * Draws a full inline block field:
     * {@code [3D icon] [text input + autocomplete] [props] [hand] [eyedropper] [Browse…]}
     * with fail-fast validation so invalid block strings never spam evaluation.
     */
    public void drawField(String fieldId, String current, Options options, Consumer<String> onCommit) {
        drawField(fieldId, current, options, 0f, onCommit);
    }

    /**
     * Same as {@link #drawField(String, String, Options, Consumer)}, reserving {@code trailingReserve}
     * pixels on the right for caller-drawn buttons (e.g. remove row button).
     */
    public void drawField(String fieldId, String current, Options options, float trailingReserve, Consumer<String> onCommit) {
        ensurePrefsLoaded();
        String ext = current == null ? "" : current;
        FieldState st = fields.computeIfAbsent(fieldId, k -> {
            FieldState fs = new FieldState();
            fs.buffer.set(ext);
            fs.lastExternal = ext;
            return fs;
        });

        ImGui.pushID(fieldId);
        float sc = Ui.s();
        float fh = ImGui.getFrameHeight();
        float gap = ImGui.getStyle().getItemSpacingX();

        boolean hasProps = options.showProperties() && !options.allowWildcard() && !options.allowWeighted()
                && BlockParsing.parse(st.buffer.get().isBlank() ? ext : st.buffer.get()) != null;
        boolean hasEyedropper = options.allowEyedropper() && hasEditorSession();
        float iconW = fh + 2 * sc;
        float propsW = hasProps ? fh + 2 * sc : 0f;
        float handW = options.allowHand() ? fh + 2 * sc : 0f;
        float eyeW = hasEyedropper ? fh + 2 * sc : 0f;
        float browseW = ImGui.calcTextSizeX(BUTTON_LABEL) + 2 * ImGui.getStyle().getFramePaddingX();
        float extrasW = iconW + gap
                + (propsW > 0 ? propsW + gap : 0)
                + (handW > 0 ? handW + gap : 0)
                + (eyeW > 0 ? eyeW + gap : 0)
                + browseW + gap
                + trailingReserve;

        float inputW = Math.max(70 * sc, ImGui.getContentRegionAvailX() - extrasW);

        // 1. 3D block icon preview
        float ix = ImGui.getCursorScreenPosX(), iy = ImGui.getCursorScreenPosY();
        ImDrawList dl = ImGui.getWindowDrawList();
        dl.addRectFilled(ix, iy, ix + iconW, iy + fh, Ui.c(MubTheme.SURFACE));
        String previewId = iconPreviewTarget(st.buffer.get(), ext, options);
        if (!previewId.isEmpty()) {
            icons.draw(dl, previewId, ix + 2 * sc, iy + 2 * sc, Math.max(8, Math.min(iconW, fh) - 4 * sc));
        } else {
            dl.addText(ix + iconW * 0.3f, iy + (fh - ImGui.getTextLineHeight()) * 0.5f,
                    Ui.c(MubTheme.DIM), "·");
        }
        String err = cachedError(st, options);
        if (err != null) {
            dl.addRect(ix, iy, ix + iconW, iy + fh, Ui.c(MubTheme.ERR), 0f, 0, 1.5f);
        } else {
            dl.addRect(ix, iy, ix + iconW, iy + fh, Ui.c(MubTheme.LINE));
        }
        ImGui.dummy(iconW, fh);
        if (ImGui.isItemHovered()) {
            if (err != null) ImGui.setTooltip("Invalid block: " + err);
            else if (!previewId.isEmpty()) ImGui.setTooltip(previewId);
        }
        ImGui.sameLine(0, gap);

        // 2. Sync buffer when caller value changes externally and input is not actively edited
        boolean wasDifferentExt = !ext.equals(st.lastExternal);
        if (wasDifferentExt && !st.dirty) {
            st.buffer.set(ext);
            st.lastExternal = ext;
            st.lastValidated = null;
        }

        // 3. Text input with red error frame when invalid
        if (err != null) {
            ImGui.pushStyleColor(ImGuiCol.Border, Ui.c(MubTheme.ERR));
            ImGui.pushStyleVar(ImGuiStyleVar.FrameBorderSize, 1.5f);
        }
        ImGui.setNextItemWidth(inputW);
        boolean enter = ImGui.inputTextWithHint("##in", options.hint(), st.buffer, ImGuiInputTextFlags.EnterReturnsTrue);
        boolean active = ImGui.isItemActive();
        boolean edited = ImGui.isItemEdited();
        boolean deactivated = ImGui.isItemDeactivated();
        float inMinX = ImGui.getItemRectMinX(), inMaxX = ImGui.getItemRectMaxX(), inMaxY = ImGui.getItemRectMaxY();
        if (err != null) {
            ImGui.popStyleVar();
            ImGui.popStyleColor();
            if (ImGui.isItemHovered()) ImGui.setTooltip("Invalid block: " + err + "\nPrevious valid value stays active.");
        }

        if (edited) {
            st.dirty = true;
            st.lastEditNanos = System.nanoTime();
            st.acDismissed = false;
            st.acIndex = 0;
            st.lastValidated = null;
        }
        boolean acAccepted = false;
        if (active && !st.acDismissed) {
            boolean[] acceptedFlag = {false};
            drawAutocomplete(st, options, inMinX, inMaxX, inMaxY, enter, accepted -> {
                acceptedFlag[0] = true;
                String next = applyToken(st.buffer.get(), accepted, options);
                commitValue(st, next, options, onCommit);
            });
            acAccepted = acceptedFlag[0];
        }
        if ((enter || deactivated) && !acAccepted) {
            st.acDismissed = true;
            String candidate = st.buffer.get().strip();
            String check = BlockCatalog.validatePattern(candidate, options.allowEmpty(), options.allowWildcard(), options.allowWeighted());
            if (check == null) {
                commitValue(st, candidate, options, onCommit);
            } else {
                st.lastValidated = candidate;
                st.error = check;
            }
        } else if (st.dirty && !acAccepted && System.nanoTime() - st.lastEditNanos >= DEBOUNCE_NANOS) {
            String candidate = st.buffer.get().strip();
            String check = BlockCatalog.validatePattern(candidate, options.allowEmpty(), options.allowWildcard(), options.allowWeighted());
            if (check == null) {
                commitValue(st, candidate, options, onCommit);
            }
        }
        if (!active && !st.dirty && !ext.equals(st.buffer.get())) {
            st.buffer.set(ext);
            st.lastExternal = ext;
            st.lastValidated = null;
        }

        // 4. Inline state property popover button
        if (hasProps) {
            ImGui.sameLine(0, gap);
            String curStateStr = st.buffer.get().isBlank() ? ext : st.buffer.get().strip();
            String propsPopup = "##props_pop";
            if (ImGui.button("≡##props", propsW, fh)) {
                popupState = BlockParsing.parse(curStateStr);
                popupDraft = curStateStr;
                ImGui.openPopup(propsPopup);
            }
            Ui.tooltip("Edit block state properties (facing, half, axis, waterlogged…)");
            drawPropsPopover(propsPopup, st, options, onCommit);
        }

        // 5. Hand button
        if (options.allowHand()) {
            ImGui.sameLine(0, gap);
            if (ImGui.button("H##hand", handW, fh)) {
                String held = BlockParsing.fromMainHand();
                if (held != null) {
                    String next = options.appendMode() ? appendEntry(st.buffer.get(), held) : held;
                    commitValue(st, next, options, onCommit);
                } else {
                    toastWarn("Hold a block in your main hand");
                }
            }
            Ui.tooltip("Use block in main hand");
        }

        // 6. Viewport eyedropper button
        if (hasEyedropper) {
            ImGui.sameLine(0, gap);
            EditorSession s = EditorSession.get();
            boolean sampling = s != null && fieldId.equals(s.blockSampleLabel);
            if (sampling) ImGui.pushStyleColor(ImGuiCol.Button, Ui.c(MubTheme.ACCENT, 0.35f));
            if (ImGui.button("◎##pick", eyeW, fh) && s != null) {
                if (sampling) {
                    s.cancelBlockSample();
                } else {
                    s.startBlockSample(fieldId, sampled -> {
                        String next = options.appendMode() ? appendEntry(st.buffer.get(), sampled) : sampled;
                        commitValue(st, next, options, onCommit);
                    });
                }
            }
            if (sampling) ImGui.popStyleColor();
            Ui.tooltip(sampling ? "Click any block in the world or schematic (RMB/Esc cancels)" : "Eyedropper: pick a block from the viewport");
        }

        // 7. Full browser popup
        ImGui.sameLine(0, gap);
        drawBrowseButton(fieldId, st.buffer.get(), options, chosen -> {
            String next = options.appendMode() ? appendEntry(st.buffer.get(), chosen) : chosen;
            commitValue(st, next, options, onCommit);
        });
        ImGui.popID();
    }

    /** Draws only the compact {@code Browse…} button and its popup. */
    public void draw(String state, Consumer<String> choose) {
        drawBrowseButton("legacy-" + ImGui.getID(BUTTON_LABEL), state == null ? "" : state, Options.SINGLE, choose);
    }

    public void drawBrowseButton(String idKey, String state, Options options, Consumer<String> choose) {
        ensurePrefsLoaded();
        String popup = "Block selector##" + idKey;
        if (ImGui.button(BUTTON_LABEL)) {
            activePopupId = popup;
            lastFilterKey = null;
            popupDraft = state == null ? "" : state;
            popupState = options.showProperties() && !popupDraft.isBlank() ? BlockParsing.parse(popupDraft) : null;
            ImGui.openPopup(popup);
        }
        Ui.tooltip("Browse Minecraft blocks with thumbnails, tags (#logs), wildcards (*_stairs), and state properties.");
        drawBrowserPopup(popup, state == null ? "" : state, options, choose);
    }

    // ------------------------------------------------------------------ autocomplete

    private void drawAutocomplete(FieldState st, Options options, float minX, float maxX, float maxY, boolean enter, Consumer<String> onAccept) {
        String token = currentToken(st.buffer.get(), options);
        if (token.isEmpty()) return;
        if (!token.equals(st.suggestionQuery)) {
            st.suggestionQuery = token;
            st.suggestions = BlockCatalog.suggest(token, 8);
            st.acIndex = 0;
        }
        if (st.suggestions.isEmpty()) return;

        if (ImGui.isKeyPressed(ImGuiKey.DownArrow)) st.acIndex = (st.acIndex + 1) % st.suggestions.size();
        if (ImGui.isKeyPressed(ImGuiKey.UpArrow)) st.acIndex = (st.acIndex + st.suggestions.size() - 1) % st.suggestions.size();
        if (ImGui.isKeyPressed(ImGuiKey.Escape)) {
            st.acDismissed = true;
            return;
        }
        boolean exactValid = BlockCatalog.validatePattern(token, false, options.allowWildcard(), options.allowWeighted()) == null;
        if (ImGui.isKeyPressed(ImGuiKey.Tab) || (enter && (!exactValid || st.acIndex > 0))) {
            onAccept.accept(st.suggestions.get(Math.clamp(st.acIndex, 0, st.suggestions.size() - 1)).id());
            st.acDismissed = true;
            return;
        }

        float sc = Ui.s();
        float rowH = Math.max(24 * sc, ImGui.getTextLineHeight() + 6 * sc);
        float w = Math.max(260 * sc, maxX - minX);
        float h = st.suggestions.size() * rowH + 8 * sc;
        ImGui.setNextWindowPos(minX, maxY + 2 * sc, ImGuiCond.Always);
        ImGui.setNextWindowSize(w, h, ImGuiCond.Always);
        int flags = ImGuiWindowFlags.NoTitleBar | ImGuiWindowFlags.NoResize | ImGuiWindowFlags.NoMove
                | ImGuiWindowFlags.NoSavedSettings | ImGuiWindowFlags.NoFocusOnAppearing | ImGuiWindowFlags.NoNavFocus;
        ImGui.pushStyleVar(ImGuiStyleVar.WindowPadding, 4 * sc, 4 * sc);
        ImGui.pushStyleColor(ImGuiCol.WindowBg, Ui.c(MubTheme.PANEL, 0.98f));
        ImGui.pushStyleColor(ImGuiCol.Border, Ui.c(MubTheme.ACCENT, 0.65f));
        if (ImGui.begin("##block_ac_" + System.identityHashCode(st), flags)) {
            var draw = ImGui.getWindowDrawList();
            for (int i = 0; i < st.suggestions.size(); i++) {
                BlockCatalog.Entry entry = st.suggestions.get(i);
                float rx = ImGui.getCursorScreenPosX(), ry = ImGui.getCursorScreenPosY();
                boolean selected = i == st.acIndex;
                if (ImGui.selectable("##ac_" + entry.id(), selected, 0, 0, rowH)) {
                    onAccept.accept(entry.id());
                    st.acDismissed = true;
                }
                icons.draw(draw, entry.id(), rx + 2 * sc, ry + 2 * sc, rowH - 4 * sc);
                draw.addText(rx + rowH + 4 * sc, ry + (rowH - ImGui.getTextLineHeight()) * 0.5f,
                        Ui.c(selected ? MubTheme.ACCENT : MubTheme.FG), entry.name());
                String shortId = BlockCatalog.stripNamespace(entry.id());
                float idW = ImGui.calcTextSizeX(shortId);
                if (w > rowH + ImGui.calcTextSizeX(entry.name()) + idW + 24 * sc) {
                    draw.addText(rx + w - idW - 14 * sc, ry + (rowH - ImGui.getTextLineHeight()) * 0.5f,
                            Ui.c(MubTheme.DIM), shortId);
                }
            }
        }
        ImGui.end();
        ImGui.popStyleColor(2);
        ImGui.popStyleVar();
    }

    // ------------------------------------------------------------------ property editor popover

    private void drawPropsPopover(String popup, FieldState st, Options options, Consumer<String> onCommit) {
        float sc = Ui.s();
        ImGui.setNextWindowSize(310 * sc, 0, ImGuiCond.Appearing);
        if (!ImGui.beginPopup(popup)) return;
        if (popupState == null) {
            ImGui.textDisabled("No editable block state");
            ImGui.endPopup();
            return;
        }
        boolean changed = drawStateProperties(popupState, next -> {
            popupState = next;
            popupDraft = BlockCatalog.formatState(next, compactProps);
        });
        if (changed) {
            commitValue(st, popupDraft, options, onCommit);
        }
        ImGui.separator();
        if (ImGui.checkbox("Omit default properties", compactProps)) {
            compactProps = !compactProps;
            popupDraft = BlockCatalog.formatState(popupState, compactProps);
            commitValue(st, popupDraft, options, onCommit);
        }
        ImGui.sameLine();
        if (ImGui.smallButton("Reset")) {
            popupState = popupState.getBlock().defaultBlockState();
            popupDraft = BlockCatalog.formatState(popupState, compactProps);
            commitValue(st, popupDraft, options, onCommit);
        }
        ImGui.textDisabled(popupDraft);
        ImGui.endPopup();
    }

    private boolean drawStateProperties(BlockState state, Consumer<BlockState> onChange) {
        var props = state.getProperties();
        if (props.isEmpty()) {
            ImGui.textDisabled("This block has no extra properties.");
            return false;
        }
        boolean changed = false;
        for (Property<?> raw : props) {
            ImGui.pushID("prop_" + raw.getName());
            if (raw instanceof BooleanProperty bp) {
                boolean cur = state.getValue(bp);
                if (ImGui.checkbox(raw.getName(), cur)) {
                    onChange.accept(state.setValue(bp, !cur));
                    changed = true;
                }
            } else if (raw instanceof IntegerProperty ip) {
                int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
                for (int v : ip.getPossibleValues()) {
                    if (v < lo) lo = v;
                    if (v > hi) hi = v;
                }
                int[] buf = {state.getValue(ip)};
                ImGui.setNextItemWidth(130 * Ui.s());
                if (ImGui.sliderInt(raw.getName(), buf, lo, hi)) {
                    onChange.accept(state.setValue(ip, Math.clamp(buf[0], lo, hi)));
                    changed = true;
                }
            } else {
                String curName = BlockCatalog.propertyValueName(raw, state.getValue(raw));
                ImGui.setNextItemWidth(140 * Ui.s());
                if (ImGui.beginCombo(raw.getName(), curName)) {
                    for (Object val : raw.getPossibleValues()) {
                        String name = BlockCatalog.propertyValueName(raw, val);
                        if (ImGui.selectable(name, name.equals(curName))) {
                            onChange.accept(BlockCatalog.withPropertyValue(state, raw, val));
                            changed = true;
                        }
                    }
                    ImGui.endCombo();
                }
            }
            ImGui.popID();
        }
        return changed;
    }

    // ------------------------------------------------------------------ full browser popup

    private void drawBrowserPopup(String popup, String state, Options options, Consumer<String> choose) {
        float sc = Ui.s();
        var vp = ImGui.getMainViewport();
        float popupW = Math.min(540 * sc, vp.getSizeX() * .94f);
        float popupH = Math.min(540 * sc, vp.getSizeY() * .85f);
        ImGui.setNextWindowSize(popupW, popupH, ImGuiCond.Appearing);
        ImGui.setNextWindowSizeConstraints(Math.min(360 * sc, popupW), Math.min(320 * sc, popupH),
                vp.getSizeX() * .96f, vp.getSizeY() * .92f);
        ImGui.pushStyleColor(ImGuiCol.PopupBg, Ui.c(MubTheme.PANEL, 1f));
        ImGui.pushStyleColor(ImGuiCol.Border, Ui.c(MubTheme.BORDER_HI));
        boolean open = ImGui.beginPopup(popup, ImGuiWindowFlags.NoSavedSettings);
        if (!open) {
            ImGui.popStyleColor(2);
            return;
        }
        if (ImGui.isWindowAppearing()) {
            ImGui.setKeyboardFocusHere();
            lastFilterKey = null;
        }

        // Top search bar + view mode toggle
        float toggleW = 48 * sc, gap = ImGui.getStyle().getItemSpacingX();
        ImGui.setNextItemWidth(Math.max(120 * sc, ImGui.getContentRegionAvailX() - toggleW - gap));
        boolean refilter = ImGui.inputTextWithHint("##block-search", "Search name, ID, #tag, or *_stairs", search);
        ImGui.sameLine(0, gap);
        if (ImGui.button(gridMode ? "List" : "Grid", toggleW, 0)) gridMode = !gridMode;
        Ui.tooltip("Switch between thumbnail grid and list view");

        // Category pills
        for (BlockCatalog.Category opt : BlockCatalog.Category.values()) {
            boolean active = opt == category;
            if (active) ImGui.pushStyleColor(ImGuiCol.Button, Ui.c(MubTheme.ACCENT, 0.30f));
            if (ImGui.smallButton(opt.label)) {
                category = opt;
                refilter = true;
            }
            if (active) ImGui.popStyleColor();
            if (opt != BlockCatalog.Category.OTHER) {
                ImGui.sameLine(0, 4 * sc);
                if (ImGui.getContentRegionAvailX() < 70 * sc) ImGui.newLine();
            }
        }

        String filterKey = search.get() + "|" + category.name();
        if (refilter || !filterKey.equals(lastFilterKey)) {
            matches = BlockCatalog.filter(search.get(), category);
            lastFilterKey = filterKey;
        }

        // Favorites & recents quick strip
        List<String> favs = BlockCatalog.favorites();
        List<String> recs = BlockCatalog.recents();
        if (!favs.isEmpty() || !recs.isEmpty()) {
            drawQuickStrip("Fav", favs, true, choose, options, sc);
            if (!recs.isEmpty()) drawQuickStrip("Recent", recs, false, choose, options, sc);
            ImGui.separator();
        }

        // Results area (explicit positive height so ImGui's AlwaysAutoResize popup cannot collapse it)
        float bottomReserve = options.showProperties() && popupState != null && !popupState.getProperties().isEmpty()
                ? 112 * sc : 26 * sc;
        float padX = ImGui.getStyle().getWindowPaddingX();
        float padY = ImGui.getStyle().getWindowPaddingY();
        float resultsW = Math.max(260 * sc, popupW - 2 * padX);
        float resultsH = Math.max(180 * sc, popupH - ImGui.getCursorPosY() - bottomReserve - padY);
        String selectedBase = BlockCatalog.baseBlockId(state);

        ImGui.beginChild("##block-results", resultsW, resultsH, true);
        if (refilter) ImGui.setScrollY(0);
        if (matches.isEmpty()) {
            ImGui.textDisabled("No blocks match. Try a name, #logs, or *_stairs.");
        } else if (gridMode) {
            drawGridResults(selectedBase, options, choose, sc);
        } else {
            drawListResults(selectedBase, options, choose, sc);
        }
        ImGui.endChild();

        // Bottom state property editor + Apply bar
        if (options.showProperties() && popupState != null && !popupState.getProperties().isEmpty()) {
            ImGui.separatorText("Block state");
            ImGui.beginChild("##block-props-panel", 0, 56 * sc, false);
            drawStateProperties(popupState, next -> {
                popupState = next;
                popupDraft = BlockCatalog.formatState(next, compactProps);
            });
            ImGui.endChild();
            if (ImGui.button("Apply " + popupDraft)) {
                BlockCatalog.recordRecent(popupDraft);
                savePrefs();
                choose.accept(popupDraft);
                ImGui.closeCurrentPopup();
            }
            ImGui.sameLine();
            if (ImGui.checkbox("Compact", compactProps)) {
                compactProps = !compactProps;
                popupDraft = BlockCatalog.formatState(popupState, compactProps);
            }
            ImGui.sameLine();
            if (ImGui.smallButton("Reset")) {
                popupState = popupState.getBlock().defaultBlockState();
                popupDraft = BlockCatalog.formatState(popupState, compactProps);
            }
        } else {
            Ui.smallDim(matches.size() + " blocks · Right-click a block to star favorite");
        }
        ImGui.endPopup();
        ImGui.popStyleColor(2);
    }

    private void drawQuickStrip(String label, List<String> ids, boolean isFav, Consumer<String> choose, Options options, float sc) {
        if (ids.isEmpty()) return;
        float tile = 26 * sc;
        ImGui.alignTextToFramePadding();
        Ui.smallDim(label);
        ImGui.sameLine(0, 4 * sc);
        var draw = ImGui.getWindowDrawList();
        for (int i = 0; i < ids.size(); i++) {
            String id = ids.get(i);
            if (ImGui.getContentRegionAvailX() < tile + 4 * sc) break;
            ImGui.pushID((isFav ? "fav_" : "rec_") + id);
            float x = ImGui.getCursorScreenPosX(), y = ImGui.getCursorScreenPosY();
            if (ImGui.invisibleButton("##tile", tile, tile)) {
                selectBlock(id, options, choose);
            }
            if (ImGui.isItemClicked(1)) {
                BlockCatalog.toggleFavorite(id);
                savePrefs();
            }
            boolean hovered = ImGui.isItemHovered();
            draw.addRectFilled(x, y, x + tile, y + tile, Ui.c(hovered ? MubTheme.HOVER : MubTheme.SURFACE));
            draw.addRect(x, y, x + tile, y + tile, Ui.c(hovered ? MubTheme.ACCENT : MubTheme.LINE));
            icons.draw(draw, id, x + 2 * sc, y + 2 * sc, tile - 4 * sc);
            if (hovered) ImGui.setTooltip(id + "\nLeft-click to select · Right-click to " + (BlockCatalog.isFavorite(id) ? "unstar" : "star"));
            ImGui.popID();
            if (i + 1 < ids.size()) ImGui.sameLine(0, 3 * sc);
        }
    }

    private void drawGridResults(String selectedBase, Options options, Consumer<String> choose, float sc) {
        float tile = 44 * sc;
        float gap = 4 * sc;
        float availW = Math.max(tile, ImGui.getContentRegionAvailX());
        int cols = Math.max(1, (int) ((availW + gap) / (tile + gap)));
        int rows = (matches.size() + cols - 1) / cols;
        var draw = ImGui.getWindowDrawList();
        ImGuiListClipper clipper = new ImGuiListClipper();
        clipper.begin(rows, tile + gap);
        while (clipper.step()) {
            for (int r = clipper.getDisplayStart(); r < clipper.getDisplayEnd(); r++) {
                for (int c = 0; c < cols; c++) {
                    int idx = r * cols + c;
                    if (idx >= matches.size()) break;
                    BlockCatalog.Entry entry = matches.get(idx);
                    if (c > 0) ImGui.sameLine(0, gap);
                    float x = ImGui.getCursorScreenPosX(), y = ImGui.getCursorScreenPosY();
                    boolean isSel = entry.id().equals(selectedBase);
                    boolean isFav = BlockCatalog.isFavorite(entry.id());
                    if (ImGui.invisibleButton("##g_" + entry.id(), tile, tile)) {
                        selectBlock(entry.id(), options, choose);
                    }
                    if (ImGui.isItemClicked(1)) {
                        BlockCatalog.toggleFavorite(entry.id());
                        savePrefs();
                    }
                    boolean hovered = ImGui.isItemHovered();
                    draw.addRectFilled(x, y, x + tile, y + tile,
                            Ui.c(isSel ? MubTheme.ACCENT : hovered ? MubTheme.HOVER : MubTheme.SURFACE, isSel ? 0.25f : 1f));
                    draw.addRect(x, y, x + tile, y + tile,
                            Ui.c(isSel ? MubTheme.ACCENT : hovered ? MubTheme.BORDER_HI : MubTheme.LINE));
                    icons.draw(draw, entry.id(), x + 4 * sc, y + 4 * sc, tile - 8 * sc);
                    if (isFav) {
                        draw.addCircleFilled(x + tile - 6 * sc, y + 6 * sc, 3 * sc, Ui.c(0xF5C542));
                    }
                    if (hovered) {
                        String tip = entry.name() + "\n" + entry.id();
                        if (!entry.tags().isEmpty()) {
                            tip += "\nTags: " + entry.tags().stream().limit(4)
                                    .map(t -> "#" + BlockCatalog.stripNamespace(t))
                                    .reduce((a, b) -> a + " " + b).orElse("");
                        }
                        tip += "\nRight-click to " + (isFav ? "unstar" : "star");
                        ImGui.setTooltip(tip);
                    }
                }
            }
        }
        clipper.destroy();
    }

    private void drawListResults(String selectedBase, Options options, Consumer<String> choose, float sc) {
        float rowHeight = Math.max(34 * sc, ImGui.getTextLineHeight() + 6 * sc);
        var draw = ImGui.getWindowDrawList();
        ImGuiListClipper clipper = new ImGuiListClipper();
        clipper.begin(matches.size(), rowHeight + ImGui.getStyle().getItemSpacingY());
        while (clipper.step()) {
            for (int i = clipper.getDisplayStart(); i < clipper.getDisplayEnd(); i++) {
                BlockCatalog.Entry entry = matches.get(i);
                float x = ImGui.getCursorScreenPosX(), y = ImGui.getCursorScreenPosY();
                boolean isFav = BlockCatalog.isFavorite(entry.id());
                if (ImGui.selectable("##" + entry.id(), entry.id().equals(selectedBase), 0, 0, rowHeight)) {
                    selectBlock(entry.id(), options, choose);
                }
                if (ImGui.isItemClicked(1)) {
                    BlockCatalog.toggleFavorite(entry.id());
                    savePrefs();
                }
                icons.draw(draw, entry.id(), x + 3, y + 3, rowHeight - 6);
                float textX = x + rowHeight + 6;
                if (isFav) {
                    draw.addCircleFilled(textX + 3 * sc, y + rowHeight * 0.5f, 3 * sc, Ui.c(0xF5C542));
                    textX += 10 * sc;
                }
                draw.addText(textX, y + (rowHeight - ImGui.getTextLineHeight()) / 2,
                        ImGui.getColorU32(ImGuiCol.Text), entry.name());
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(entry.name() + "\n" + entry.id() + "\nRight-click to " + (isFav ? "unstar" : "star"));
                }
            }
        }
        clipper.destroy();
    }

    private void selectBlock(String id, Options options, Consumer<String> choose) {
        BlockCatalog.recordRecent(id);
        savePrefs();
        if (options.showProperties() && !options.appendMode()) {
            BlockState parsed = BlockParsing.parse(id);
            if (parsed != null) {
                popupState = parsed;
                popupDraft = BlockCatalog.formatState(parsed, compactProps);
            }
        }
        choose.accept(id);
        ImGui.closeCurrentPopup();
    }

    // ------------------------------------------------------------------ helpers

    private void commitValue(FieldState st, String value, Options options, Consumer<String> onCommit) {
        String clean = value == null ? "" : value.strip();
        st.buffer.set(clean);
        st.lastExternal = clean;
        st.dirty = false;
        st.lastValidated = clean;
        st.error = BlockCatalog.validatePattern(clean, options.allowEmpty(), options.allowWildcard(), options.allowWeighted());
        if (st.error == null) {
            if (!clean.isEmpty() && !options.allowWildcard() && !options.allowWeighted()) {
                BlockCatalog.recordRecent(clean);
                savePrefs();
            }
            onCommit.accept(clean);
        }
    }

    private String cachedError(FieldState st, Options options) {
        String cur = st.buffer.get();
        if (!cur.equals(st.lastValidated)) {
            st.lastValidated = cur;
            st.error = BlockCatalog.validatePattern(cur, options.allowEmpty(), options.allowWildcard(), options.allowWeighted());
        }
        return st.error;
    }

    private static String iconPreviewTarget(String buf, String fallback, Options options) {
        String src = buf == null || buf.isBlank() ? (options.allowEmpty() ? "" : fallback) : buf.strip();
        if (src.isEmpty()) return "";
        if (options.allowWeighted() || options.allowWildcard()) {
            var entries = BlockParsing.parseEntries(src);
            if (entries.isEmpty()) return "";
            String first = entries.getFirst().blockState().strip();
            if (BlockCatalog.hasWildcard(first) || first.startsWith("#")) return "";
            return first;
        }
        return src;
    }

    private static String currentToken(String text, Options options) {
        if (text == null || text.isEmpty()) return "";
        if (!options.appendMode()) return text.strip();
        int comma = text.lastIndexOf(',');
        String tail = comma >= 0 ? text.substring(comma + 1) : text;
        int pct = tail.indexOf('%');
        if (pct >= 0) tail = tail.substring(pct + 1);
        return tail.strip();
    }

    private static String applyToken(String full, String replacement, Options options) {
        if (!options.appendMode()) return replacement;
        int comma = full.lastIndexOf(',');
        String head = comma >= 0 ? full.substring(0, comma + 1) : "";
        String tail = comma >= 0 ? full.substring(comma + 1) : full;
        int pct = tail.indexOf('%');
        String prefix = pct >= 0 ? tail.substring(0, pct + 1) : "";
        return head + prefix + replacement;
    }

    private static String appendEntry(String current, String block) {
        String cur = current == null ? "" : current.strip();
        if (cur.isEmpty()) return block;
        return cur.endsWith(",") ? cur + block : cur + "," + block;
    }

    private void ensurePrefsLoaded() {
        if (prefsLoaded) return;
        try {
            EditorSession s = EditorSession.get();
            if (s != null) {
                BlockCatalog.loadPrefs(s.uiSetting("blocks.prefs", ""));
                prefsLoaded = true;
            }
        } catch (RuntimeException ignored) { }
    }

    private void savePrefs() {
        try {
            EditorSession s = EditorSession.get();
            if (s != null) s.setUiSetting("blocks.prefs", BlockCatalog.serializePrefs());
        } catch (RuntimeException ignored) { }
    }

    private static boolean hasEditorSession() {
        try {
            EditorSession s = EditorSession.get();
            return s != null && !s.workbench.open;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static void toastWarn(String msg) {
        try {
            EditorSession s = EditorSession.get();
            if (s != null) s.toast(dev.vitruvius.editor.ui.ToastQueue.Level.WARN, msg);
        } catch (RuntimeException ignored) { }
    }
}
