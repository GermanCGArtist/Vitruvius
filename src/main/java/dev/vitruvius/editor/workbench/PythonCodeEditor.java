package dev.vitruvius.editor.workbench;

import dev.liskov.ui.theme.MubTheme;
import dev.vitruvius.editor.view.Ui;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.ImGuiInputTextCallbackData;
import imgui.callback.ImGuiInputTextCallback;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiInputTextFlags;
import imgui.flag.ImGuiKey;
import imgui.flag.ImGuiMouseButton;
import imgui.flag.ImGuiStyleVar;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImBoolean;
import imgui.type.ImString;

import java.awt.Desktop;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Houdini-inspired Python SOP code editor for {@link AssemblyGraph.Op#PYTHON} nodes:
 * syntax highlighting, sticky line-number gutter, live + runtime error line badges,
 * bracket matching, indent guides, context-aware autocomplete (API + local symbols + Minecraft block IDs),
 * inline signature calltips, smart indent/comment/duplicate/move shortcuts, Find &amp; Replace,
 * snippet presets, Pop-Out expanded window, and External Editor file watching.
 */
final class PythonCodeEditor {
    private static final int SYNTAX_COLOR_KEYWORD      = rgba(0xFF, 0x7B, 0x72, 0xFF);
    private static final int SYNTAX_COLOR_BUILTIN      = rgba(0x79, 0xC0, 0xFF, 0xFF);
    private static final int SYNTAX_COLOR_FUNCTION     = rgba(0xD2, 0xA8, 0xFF, 0xFF);
    private static final int SYNTAX_COLOR_METHOD       = rgba(0x56, 0xD4, 0xDD, 0xFF);
    private static final int SYNTAX_COLOR_STRING       = rgba(0xE5, 0xC0, 0x7B, 0xFF);
    private static final int SYNTAX_COLOR_BLOCK_ID     = rgba(0x56, 0xD3, 0x64, 0xFF);
    private static final int SYNTAX_COLOR_FSTRING_EXPR = rgba(0xFF, 0xA6, 0x57, 0xFF);
    private static final int SYNTAX_COLOR_NUMBER       = rgba(0xF2, 0xCC, 0x60, 0xFF);
    private static final int SYNTAX_COLOR_COMMENT      = rgba(0x7A, 0x84, 0x90, 0xFF);
    private static final int SYNTAX_COLOR_OPERATOR     = rgba(0x9E, 0xC1, 0xE6, 0xFF);
    private static final int SYNTAX_COLOR_DECORATOR    = rgba(0xFF, 0xA6, 0x57, 0xFF);

    private static final boolean IS_MAC = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
    private static boolean isSuperDown(imgui.ImGuiIO io) {
        return io.getKeySuper()
                || dev.liskov.ui.host.LiskovUiHost.isKeyDown(org.lwjgl.glfw.GLFW.GLFW_KEY_LEFT_SUPER)
                || dev.liskov.ui.host.LiskovUiHost.isKeyDown(org.lwjgl.glfw.GLFW.GLFW_KEY_RIGHT_SUPER);
    }
    private static boolean primaryMod(imgui.ImGuiIO io) {
        return io.getKeyCtrl() || (IS_MAC && isSuperDown(io));
    }

    private static int rgba(int r, int g, int b, int a) {
        return ((a & 0xFF) << 24) | ((b & 0xFF) << 16) | ((g & 0xFF) << 8) | (r & 0xFF);
    }

    private final ImString buffer = new ImString(65536);
    { buffer.inputData.isResizable = true; }

    private String nodeId;
    private String loadedCode = "";
    private String syntaxError;
    private boolean editing;

    // Cursor & selection tracked in Java char indices
    private int cursorPos;
    private int selStart;
    private int selEnd;
    private int lastCursorLine = 1;
    private int lastCursorCol = 0;
    private boolean scrollToCursor;
    private PythonEditorOps.EditResult pendingEdit;

    // Tokenization cache keyed by text
    private String cachedTokenText;
    private List<String> cachedLines = List.of("");
    private List<PythonSyntax.LineTokens> cachedTokens = List.of();
    private int maxLineChars = 40;

    // Autocomplete & calltip state
    private boolean acOpen;
    private int acIndex;
    private PythonCompletion.Context acContext;
    private int savedNavCursor = -1;
    private boolean acPopupClicked;

    // Find & replace bar
    private boolean findOpen;
    private boolean replaceOpen;
    private boolean findFocusPending;
    private boolean findMatchCase;
    private final ImString findQuery = new ImString(256);
    private final ImString replaceQuery = new ImString(256);
    private int findActiveIdx;

    // Pop-out window & API help drawer
    private boolean popOutOpen;
    private boolean apiHelpOpen;
    private String popOutNodeId;
    private String statusNote = "";
    private long statusNoteUntilMs;

    // External editor file watch
    private Path externalFile;
    private String externalNodeId;
    private FileTime externalMtime;
    private long lastExternalPollMs;

    private final ImGuiInputTextCallback callback = new ImGuiInputTextCallback() {
        @Override
        public void accept(ImGuiInputTextCallbackData data) {
            int flag = data.getEventFlag();
            if ((flag & ImGuiInputTextFlags.CallbackCharFilter) != 0) {
                // ImGui also filters clipboard characters. Leave them and queued shortcut edits intact.
                var io = ImGui.getIO();
                if (pendingEdit != null || primaryMod(io) || io.getKeySuper()
                        || (io.getKeyShift() && ImGui.isKeyPressed(ImGuiKey.Insert))) return;
            }

            String bufText = data.getBuf();
            if (bufText == null) bufText = "";

            if ((flag & ImGuiInputTextFlags.CallbackCharFilter) != 0) {
                int ch = data.getEventChar();
                if (ch > 0 && ch < 128 && data.getSelectionStart() == data.getSelectionEnd()) {
                    int charCur = PythonEditorOps.utf8ByteToCharIndex(bufText, data.getCursorPos());
                    PythonEditorOps.AutoCloseResult close = PythonEditorOps.autoClose(bufText, charCur, (char) ch);
                    if (close != null) {
                        if (close.skipNext()) {
                            data.setEventChar(0);
                            int nextPos = Math.min(bufText.length(), charCur + 1);
                            pendingEdit = new PythonEditorOps.EditResult(bufText, nextPos, nextPos, nextPos);
                            return;
                        } else if (!close.insert().isEmpty()) {
                            data.setEventChar(0);
                            String next = bufText.substring(0, charCur) + close.insert() + bufText.substring(charCur);
                            int nextPos = charCur + close.cursorAdvance();
                            pendingEdit = new PythonEditorOps.EditResult(next, nextPos, nextPos, nextPos);
                            return;
                        }
                    }
                }
                return;
            }

            if ((flag & ImGuiInputTextFlags.CallbackCompletion) != 0) {
                int cur = PythonEditorOps.utf8ByteToCharIndex(bufText, data.getCursorPos());
                int s0 = PythonEditorOps.utf8ByteToCharIndex(bufText, data.getSelectionStart());
                int s1 = PythonEditorOps.utf8ByteToCharIndex(bufText, data.getSelectionEnd());
                if (acOpen && acContext != null && !acContext.items().isEmpty()) {
                    pendingEdit = applyCompletionEdit(bufText, acContext, acIndex);
                    acOpen = false;
                } else {
                    boolean shift = ImGui.getIO().getKeyShift();
                    pendingEdit = PythonEditorOps.indentLines(bufText, s0, s1, shift);
                }
                return;
            }

            // CallbackAlways: apply any pending programmatic edit and sync cursor/selection
            if (pendingEdit != null) {
                PythonEditorOps.EditResult edit = pendingEdit;
                pendingEdit = null;
                if (!edit.text().equals(bufText)) {
                    data.deleteChars(0, data.getBufTextLen());
                    data.insertChars(0, edit.text());
                    bufText = edit.text();
                }
                int byteCur = PythonEditorOps.charToUtf8ByteIndex(bufText, edit.cursor());
                int byteS0 = PythonEditorOps.charToUtf8ByteIndex(bufText, edit.selStart());
                int byteS1 = PythonEditorOps.charToUtf8ByteIndex(bufText, edit.selEnd());
                data.setCursorPos(byteCur);
                data.setSelectionStart(byteS0);
                data.setSelectionEnd(byteS1);
                scrollToCursor = true;
            } else if (savedNavCursor >= 0) {
                int byteCur = PythonEditorOps.charToUtf8ByteIndex(bufText, savedNavCursor);
                savedNavCursor = -1;
                data.setCursorPos(byteCur);
                data.setSelectionStart(byteCur);
                data.setSelectionEnd(byteCur);
            }

            cursorPos = PythonEditorOps.utf8ByteToCharIndex(bufText, data.getCursorPos());
            selStart = PythonEditorOps.utf8ByteToCharIndex(bufText, data.getSelectionStart());
            selEnd = PythonEditorOps.utf8ByteToCharIndex(bufText, data.getSelectionEnd());
            int ln = PythonEditorOps.lineOf(bufText, cursorPos);
            int col = PythonEditorOps.colOf(bufText, cursorPos);
            if (ln != lastCursorLine || col != lastCursorCol) {
                lastCursorLine = ln;
                lastCursorCol = col;
                scrollToCursor = true;
            }
        }
    };

    void drawInline(
            AssemblyGraph.Node n,
            GraphEvaluator.NodeError runtimeError,
            Supplier<List<String>> blockIds,
            Consumer<String> onApply) {
        syncNode(n);
        float sc = Ui.s();
        float availH = ImGui.getContentRegionAvailY();
        float height = Math.max(190 * sc, Math.min(440 * sc, availH - 96 * sc));
        drawEditorBlock(n, runtimeError, blockIds, onApply, height, false);
    }

    void drawPopOut(
            AssemblyGraph graph,
            AssemblyGraph.Node selected,
            GraphEvaluator.NodeError runtimeError,
            Supplier<List<String>> blockIds,
            java.util.function.BiConsumer<AssemblyGraph.Node, String> onApply) {
        if (!popOutOpen) return;
        AssemblyGraph.Node target = null;
        if (selected != null && selected.op == AssemblyGraph.Op.PYTHON) {
            target = selected;
            popOutNodeId = selected.id;
        } else if (popOutNodeId != null && graph != null) {
            target = graph.nodes.stream().filter(x -> x.id.equals(popOutNodeId) && x.op == AssemblyGraph.Op.PYTHON).findFirst().orElse(null);
        }
        if (target == null) {
            popOutOpen = false;
            return;
        }
        syncNode(target);
        float sc = Ui.s();
        ImGui.setNextWindowSize(820 * sc, 580 * sc, ImGuiCond.Appearing);
        ImBoolean openFlag = new ImBoolean(true);
        if (ImGui.begin("Python Editor — " + target.name + "###workbench-python-popout", openFlag)) {
            float availH = ImGui.getContentRegionAvailY();
            float outH = Math.min(130 * sc, Math.max(70 * sc, availH * 0.22f));
            float codeH = Math.max(180 * sc, availH - outH - 80 * sc);
            AssemblyGraph.Node finalTarget = target;
            drawEditorBlock(target, runtimeError, blockIds, code -> onApply.accept(finalTarget, code), codeH, true);
        }
        ImGui.end();
        if (!openFlag.get()) popOutOpen = false;
    }

    void tickExternalWatch(AssemblyGraph graph, java.util.function.BiConsumer<AssemblyGraph.Node, String> onExternalSave) {
        if (externalFile == null || externalNodeId == null || graph == null) return;
        long now = System.currentTimeMillis();
        if (now - lastExternalPollMs < 500) return;
        lastExternalPollMs = now;
        if (!Files.isRegularFile(externalFile)) return;
        try {
            FileTime mtime = Files.getLastModifiedTime(externalFile);
            if (Objects.equals(mtime, externalMtime)) return;
            externalMtime = mtime;
            String disk = PythonNode.unwrapGraphScript(Files.readString(externalFile).replace("\r", ""));
            AssemblyGraph.Node target = graph.nodes.stream()
                    .filter(n -> n.id.equals(externalNodeId) && n.op == AssemblyGraph.Op.PYTHON)
                    .findFirst().orElse(null);
            if (target == null) return;
            if (!Objects.equals(disk, target.code)) {
                if (target.id.equals(nodeId)) {
                    buffer.set(disk, true);
                    loadedCode = disk;
                    syntaxError = checkSyntax(disk);
                }
                onExternalSave.accept(target, disk);
                setStatus("Reloaded external script");
            }
        } catch (IOException ignored) {}
    }

    private void syncNode(AssemblyGraph.Node n) {
        String current = (n.code == null ? "" : n.code).replace("\r", "");
        if (!n.id.equals(nodeId) || (!editing && !current.equals(loadedCode))) {
            buffer.set(current, true);
            nodeId = n.id;
            loadedCode = current;
            syntaxError = checkSyntax(current);
            acOpen = false;
            pendingEdit = null;
            cursorPos = Math.min(cursorPos, current.length());
            selStart = cursorPos;
            selEnd = cursorPos;
        }
    }

    private void drawEditorBlock(
            AssemblyGraph.Node n,
            GraphEvaluator.NodeError runtimeError,
            Supplier<List<String>> blockIds,
            Consumer<String> onApply,
            float editorHeight,
            boolean isPopOut) {
        float sc = Ui.s();
        String text = buffer.get().replace("\r", "");
        String currentNodeCode = (n.code == null ? "" : n.code).replace("\r", "");
        boolean modified = !text.equals(currentNodeCode);

        // 1. Toolbar
        if (modified) ImGui.pushStyleColor(ImGuiCol.Button, Ui.c(MubTheme.ACCENT, 0.35f));
        if (ImGui.smallButton("Run (Ctrl+Enter)")) {
            commit(n, text, onApply);
            currentNodeCode = text;
            modified = false;
        }
        if (modified) ImGui.popStyleColor();
        Ui.tooltip("Apply and evaluate the Python script (Ctrl+Enter or click away).");

        ImGui.sameLine();
        if (ImGui.smallButton("Snippets")) ImGui.openPopup("##py-snippets-" + (isPopOut ? "pop" : "in"));
        if (ImGui.beginPopup("##py-snippets-" + (isPopOut ? "pop" : "in"))) {
            ImGui.textDisabled("Insert Houdini-style Python template (replaces script)");
            ImGui.separator();
            for (PythonCompletion.Snippet sn : PythonCompletion.SNIPPETS) {
                if (ImGui.selectable(sn.name())) {
                    String next = sn.code().replace("\r", "");
                    buffer.set(next, true);
                    syntaxError = checkSyntax(next);
                    commit(n, next, onApply);
                    setStatus("Loaded snippet: " + sn.name());
                }
                if (ImGui.isItemHovered()) ImGui.setTooltip(sn.description());
            }
            ImGui.endPopup();
        }

        ImGui.sameLine();
        if (ImGui.smallButton(findOpen ? "Find [on]" : "Find")) {
            findOpen = !findOpen;
            if (findOpen) findFocusPending = true;
        }
        Ui.tooltip("Find & Replace (Ctrl+F / Ctrl+H).");

        ImGui.sameLine();
        if (!isPopOut) {
            if (ImGui.smallButton("Pop Out")) {
                popOutOpen = true;
                popOutNodeId = n.id;
            }
            Ui.tooltip("Open expanded Python editor window (Alt+E).");
            ImGui.sameLine();
        }

        boolean watchingThis = externalFile != null && n.id.equals(externalNodeId);
        if (ImGui.smallButton(watchingThis ? "External [watching]" : "External...")) {
            openExternalEditor(n, text);
        }
        Ui.tooltip(watchingThis
                ? "Watching " + externalFile + "\nSave in your external editor to auto-reload."
                : "Write to a temp .py file, open in your external editor, and watch for saves.");

        ImGui.sameLine();
        if (ImGui.smallButton(apiHelpOpen ? "API [on]" : "API")) apiHelpOpen = !apiHelpOpen;
        Ui.tooltip("Toggle Python SOP quick reference.");

        // 2. Find & Replace bar
        if (findOpen) drawFindBar(n, text, onApply);

        // 3. Optional API quick reference strip / side pane
        float bodyAvailX = ImGui.getContentRegionAvailX();
        float apiSideW = apiHelpOpen && isPopOut ? Math.min(270 * sc, bodyAvailX * 0.30f) : 0f;
        if (apiHelpOpen && !isPopOut) {
            ImGui.beginChild("##py-api-inline", 0, 110 * sc, true);
            drawApiReference();
            ImGui.endChild();
        }

        float codePaneW = Math.max(120 * sc, bodyAvailX - (apiSideW > 0 ? apiSideW + 6 * sc : 0));

        // 4. Main Code Area (Scrollable Child + Sticky Gutter + Syntax Overlay + Transparent InputTextMultiline)
        int errLine = runtimeError != null ? PythonEditorOps.extractErrorLine(runtimeError.reason) : -1;
        if (errLine < 0 && syntaxError != null) errLine = PythonEditorOps.extractErrorLine(syntaxError);

        ensureTokenCache(text);
        List<PythonEditorOps.Match> findMatches = findOpen && !findQuery.isEmpty()
                ? PythonEditorOps.findMatches(text, findQuery.get(), findMatchCase)
                : List.of();
        int bracketMatch = editing ? PythonSyntax.findMatchingBracket(text, cursorPos) : -1;
        int bracketAt = -1;
        if (bracketMatch >= 0) {
            bracketAt = (cursorPos < text.length() && isBracketChar(text.charAt(cursorPos))) ? cursorPos : cursorPos - 1;
        }

        MubTheme.push(MubTheme.mono());
        float lineH = ImGui.getFontSize();
        float charW = Math.max(1f, ImGui.calcTextSizeX("M"));
        float padX = Math.round(6 * sc);
        float padY = Math.round(4 * sc);
        int digits = Math.max(2, Integer.toString(cachedLines.size()).length());
        float gutterW = Math.max(32 * sc, (digits + 2) * charW);

        String childId = isPopOut ? "##py-scroll-pop" : "##py-scroll-in";
        ImGui.pushStyleColor(ImGuiCol.ChildBg, Ui.c(MubTheme.BG));
        ImGui.pushStyleColor(ImGuiCol.Border, Ui.c(editing ? MubTheme.ACCENT : MubTheme.BORDER_HI));
        ImGui.beginChild(childId, codePaneW, editorHeight, true, ImGuiWindowFlags.HorizontalScrollbar);
        ImGui.popStyleColor(2);

        float scrollX = ImGui.getScrollX();
        float scrollY = ImGui.getScrollY();
        float viewW = ImGui.getWindowWidth();
        float viewH = ImGui.getWindowHeight();
        float childScreenX = ImGui.getCursorScreenPosX() - scrollX;
        float childScreenY = ImGui.getCursorScreenPosY() - scrollY;

        float textOriginX = ImGui.getCursorScreenPosX() + gutterW;
        float textOriginY = ImGui.getCursorScreenPosY();

        float contentW = Math.max(Math.max(60 * sc, viewW - gutterW - 12 * sc), (maxLineChars + 8) * charW + padX * 2);
        float contentH = Math.max(Math.max(60 * sc, viewH - 8 * sc), (cachedLines.size() + 3) * lineH + padY * 2);

        // Pre-handle keyboard shortcuts BEFORE ImGui consumes keys for InputTextMultiline
        boolean wasOpenBeforeKeys = acOpen;
        if (editing && ImGui.isWindowFocused(ImGuiFocusedFlagsRootAndChild())) {
            handleEditorKeys(n, text, blockIds, onApply);
        }

        // Handle auto-scroll to keep caret visible
        if (scrollToCursor) {
            scrollToCursor = false;
            float caretRelY = padY + (lastCursorLine - 1) * lineH;
            float caretRelX = gutterW + padX + lastCursorCol * charW;
            if (caretRelY < scrollY + lineH) ImGui.setScrollY(Math.max(0, caretRelY - lineH));
            else if (caretRelY + lineH * 2 > scrollY + viewH) ImGui.setScrollY(caretRelY + lineH * 2.5f - viewH);
            if (caretRelX < scrollX + gutterW + 20 * sc) ImGui.setScrollX(Math.max(0, caretRelX - gutterW - 24 * sc));
            else if (caretRelX + 24 * sc > scrollX + viewW) ImGui.setScrollX(caretRelX + 32 * sc - viewW);
        }

        // Draw background highlights behind transparent InputTextMultiline
        ImDrawList dl = ImGui.getWindowDrawList();
        int firstVis = Math.max(0, (int) Math.floor((scrollY - padY) / lineH) - 1);
        int lastVis = Math.min(cachedLines.size() - 1, (int) Math.ceil((scrollY + viewH - padY) / lineH) + 1);

        float textLeft = textOriginX + padX;
        float textTop = textOriginY + padY;

        // Current line highlight
        if (editing && lastCursorLine >= 1 && lastCursorLine <= cachedLines.size()) {
            float ly = textTop + (lastCursorLine - 1) * lineH;
            dl.addRectFilled(textOriginX, ly, textOriginX + contentW, ly + lineH, Ui.c(MubTheme.SURFACE, 0.55f));
        }
        // Error line highlight
        if (errLine >= 1 && errLine <= cachedLines.size()) {
            float ey = textTop + (errLine - 1) * lineH;
            dl.addRectFilled(textOriginX, ey, textOriginX + contentW, ey + lineH, rgba(0xE0, 0x45, 0x45, 0x3A));
            dl.addRect(textOriginX, ey, textOriginX + contentW, ey + lineH, rgba(0xF0, 0x55, 0x55, 0x90));
        }
        // Find matches highlight
        for (int mi = 0; mi < findMatches.size(); mi++) {
            PythonEditorOps.Match m = findMatches.get(mi);
            int ml = PythonEditorOps.lineOf(text, m.start()) - 1;
            if (ml < firstVis || ml > lastVis) continue;
            int mc0 = PythonEditorOps.colOf(text, m.start());
            int mc1 = PythonEditorOps.colOf(text, m.end());
            float mx0 = textLeft + mc0 * charW;
            float mx1 = textLeft + Math.max(mc0 + 1, mc1) * charW;
            float my = textTop + ml * lineH;
            int col = mi == findActiveIdx ? rgba(0xFF, 0xB8, 0x33, 0x66) : rgba(0xFF, 0xB8, 0x33, 0x2E);
            dl.addRectFilled(mx0, my, mx1, my + lineH, col);
            if (mi == findActiveIdx) dl.addRect(mx0, my, mx1, my + lineH, rgba(0xFF, 0xCC, 0x55, 0xD0));
        }
        // Bracket matching boxes
        if (bracketAt >= 0 && bracketMatch >= 0) {
            drawCharBox(dl, text, bracketAt, textLeft, textTop, charW, lineH, rgba(0x79, 0xC0, 0xFF, 0x44), rgba(0x79, 0xC0, 0xFF, 0xB0));
            drawCharBox(dl, text, bracketMatch, textLeft, textTop, charW, lineH, rgba(0x79, 0xC0, 0xFF, 0x44), rgba(0x79, 0xC0, 0xFF, 0xB0));
        }

        // Indent guides (every 4 spaces up to leading whitespace)
        int guideColor = Ui.c(MubTheme.BORDER_HI, 0.38f);
        for (int li = firstVis; li <= lastVis; li++) {
            String ln = cachedLines.get(li);
            int lead = 0;
            while (lead < ln.length() && ln.charAt(lead) == ' ') lead++;
            if (lead == ln.length() && li > 0) {
                String prev = cachedLines.get(li - 1);
                while (lead < prev.length() && prev.charAt(lead) == ' ') lead++;
            }
            float y0 = textTop + li * lineH;
            for (int col = 4; col <= lead; col += 4) {
                float gx = textLeft + col * charW;
                dl.addLine(gx, y0, gx, y0 + lineH, guideColor, 1f);
            }
        }

        // Render transparent native InputTextMultiline for native caret, selection, IME, copy/paste
        ImGui.setCursorScreenPos(textOriginX, textOriginY);
        ImGui.pushStyleVar(ImGuiStyleVar.FramePadding, padX, padY);
        ImGui.pushStyleColor(ImGuiCol.Text, 0x00000000);
        ImGui.pushStyleColor(ImGuiCol.FrameBg, 0x00000000);
        ImGui.pushStyleColor(ImGuiCol.FrameBgHovered, 0x00000000);
        ImGui.pushStyleColor(ImGuiCol.FrameBgActive, 0x00000000);
        ImGui.pushStyleColor(ImGuiCol.Border, 0x00000000);

        // CallbackCompletion handles Tab (autocomplete accept + indent/dedent) and cannot be combined with AllowTabInput
        int flags = ImGuiInputTextFlags.CallbackAlways
                | ImGuiInputTextFlags.CallbackCompletion
                | ImGuiInputTextFlags.CallbackCharFilter;
        String inputId = isPopOut ? "##py-raw-pop" : "##py-raw-in";
        boolean typed = ImGui.inputTextMultiline(inputId, buffer, contentW, contentH, flags, callback);
        boolean active = ImGui.isItemActive();
        boolean deactivated = ImGui.isItemDeactivatedAfterEdit();
        editing = active;

        ImGui.popStyleColor(5);
        ImGui.popStyleVar();

        String newText = buffer.get().replace("\r", "");
        if (!newText.equals(text)) {
            text = newText;
            ensureTokenCache(text);
            syntaxError = checkSyntax(text);
            // Recompute visible line bounds after the buffer/cache size changes (e.g. paste or select-all delete)
            int maxIdx = Math.max(0, Math.min(cachedLines.size(), cachedTokens.size()) - 1);
            firstVis = Math.max(0, Math.min(maxIdx, firstVis));
            lastVis = Math.max(-1, Math.min(maxIdx, (int) Math.ceil((scrollY + viewH - padY) / lineH) + 1));
        }

        // Post-edit handling: smart Enter indent, autocomplete trigger, Run on Ctrl+Enter or blur
        if (typed) {
            var io = ImGui.getIO();
            if (ImGui.isKeyPressed(ImGuiKey.Enter) && !primaryMod(io)) {
                if (wasOpenBeforeKeys && acContext != null && !acContext.items().isEmpty()) {
                    // Undo newline ImGui just inserted and accept completion instead
                    int nlAt = cursorPos - 1;
                    if (nlAt >= 0 && nlAt < text.length() && text.charAt(nlAt) == '\n') {
                        String withoutNl = text.substring(0, nlAt) + text.substring(nlAt + 1);
                        PythonCompletion.Context ctx = PythonCompletion.complete(withoutNl, nlAt, true, blockIds.get());
                        if (!ctx.items().isEmpty()) {
                            pendingEdit = applyCompletionEdit(withoutNl, ctx, Math.min(acIndex, ctx.items().size() - 1));
                            acOpen = false;
                        }
                    }
                } else {
                    int nlAt = cursorPos - 1;
                    if (nlAt >= 0 && nlAt < text.length() && text.charAt(nlAt) == '\n') {
                        String beforeNl = text.substring(0, nlAt) + text.substring(nlAt + 1);
                        pendingEdit = PythonEditorOps.newlineIndent(beforeNl, nlAt);
                        acOpen = false;
                    }
                }
            } else {
                refreshAutoComplete(text, cursorPos, false, blockIds.get());
            }
        }

        boolean ctrlEnter = active && primaryMod(ImGui.getIO())
                && (ImGui.isKeyPressed(ImGuiKey.Enter) || ImGui.isKeyPressed(ImGuiKey.KeypadEnter));
        if ((deactivated || ctrlEnter) && !text.equals(currentNodeCode)) {
            commit(n, text, onApply);
        }

        // Draw syntax-highlighted text over the transparent InputTextMultiline
        for (int li = firstVis; li <= lastVis; li++) {
            float y = textTop + li * lineH;
            String ln = cachedLines.get(li);
            if (ln.isEmpty()) continue;
            PythonSyntax.LineTokens lt = cachedTokens.get(li);
            for (PythonSyntax.Span sp : lt.spans()) {
                int s = Math.max(0, sp.start());
                int e = Math.min(ln.length(), sp.end());
                if (s >= e) continue;
                String part = ln.substring(s, e);
                dl.addText(textLeft + s * charW, y, colorFor(sp.kind()), part);
            }
        }

        // Sticky line-number gutter pinned to scrollX
        float gutterX = childScreenX + scrollX;
        float gutterTop = childScreenY + scrollY;
        dl.addRectFilled(gutterX, gutterTop, gutterX + gutterW, gutterTop + viewH, Ui.c(MubTheme.PANEL));
        dl.addLine(gutterX + gutterW - 1, gutterTop, gutterX + gutterW - 1, gutterTop + viewH, Ui.c(MubTheme.BORDER_HI), 1f);

        for (int li = firstVis; li <= lastVis; li++) {
            int lineNo = li + 1;
            float y = textTop + li * lineH;
            if (lineNo == errLine) {
                dl.addRectFilled(gutterX, y, gutterX + gutterW - 1, y + lineH, rgba(0xE0, 0x45, 0x45, 0x55));
            } else if (editing && lineNo == lastCursorLine) {
                dl.addRectFilled(gutterX, y, gutterX + gutterW - 1, y + lineH, Ui.c(MubTheme.SURFACE, 0.7f));
            }
            String num = Integer.toString(lineNo);
            float numW = num.length() * charW;
            int col = lineNo == errLine ? rgba(0xFF, 0x7B, 0x72, 0xFF)
                    : (editing && lineNo == lastCursorLine ? Ui.c(MubTheme.FG) : Ui.c(MubTheme.DIM));
            dl.addText(gutterX + gutterW - 6 * sc - numW, y, col, num);
        }

        // Compute screen position of caret for autocomplete & calltip overlays
        float caretScreenX = textLeft + lastCursorCol * charW;
        float caretScreenY = textTop + (lastCursorLine - 1) * lineH;

        ImGui.endChild();

        if (apiSideW > 0) {
            ImGui.sameLine();
            ImGui.beginChild("##py-api-side", apiSideW, editorHeight, true);
            drawApiReference();
            ImGui.endChild();
        }
        ImGui.popFont();

        // 5. Floating Autocomplete & Signature Calltip
        if (active) {
            PythonCompletion.Calltip calltip = PythonCompletion.calltip(text, cursorPos);
            if (calltip != null) drawCalltipOverlay(calltip, caretScreenX, caretScreenY, lineH, sc);
            if (acOpen && acContext != null && !acContext.items().isEmpty()) {
                drawAutocompletePopup(text, caretScreenX, caretScreenY, lineH, sc);
            }
        } else if (!acPopupClicked) {
            acOpen = false;
        }
        acPopupClicked = false;

        // 6. Status Bar (Ln/Col + Clickable Error Jump + Modified badge)
        drawStatusBar(text, errLine, runtimeError, modified);

        // 7. Output Console
        drawOutputConsole(n, runtimeError, sc, isPopOut);
    }

    boolean onSuperKey(int key) {
        if (!editing) return false;
        String text = pendingEdit == null ? buffer.get().replace("\r", "") : pendingEdit.text();
        int start = pendingEdit == null ? selStart : pendingEdit.selStart();
        int end = pendingEdit == null ? selEnd : pendingEdit.selEnd();
        int s0 = Math.max(0, Math.min(text.length(), Math.min(start, end)));
        int s1 = Math.max(0, Math.min(text.length(), Math.max(start, end)));
        var mc = net.minecraft.client.Minecraft.getInstance();
        return switch (key) {
            case org.lwjgl.glfw.GLFW.GLFW_KEY_A -> {
                pendingEdit = new PythonEditorOps.EditResult(text, text.length(), 0, text.length());
                yield true;
            }
            case org.lwjgl.glfw.GLFW.GLFW_KEY_C -> {
                if (s1 > s0 && mc != null && mc.keyboardHandler != null) mc.keyboardHandler.setClipboard(text.substring(s0, s1));
                yield true;
            }
            case org.lwjgl.glfw.GLFW.GLFW_KEY_X -> {
                if (s1 > s0) {
                    if (mc != null && mc.keyboardHandler != null) mc.keyboardHandler.setClipboard(text.substring(s0, s1));
                    pendingEdit = new PythonEditorOps.EditResult(text.substring(0, s0) + text.substring(s1), s0, s0, s0);
                }
                yield true;
            }
            case org.lwjgl.glfw.GLFW.GLFW_KEY_V -> {
                String clip = mc != null && mc.keyboardHandler != null ? mc.keyboardHandler.getClipboard() : null;
                if (clip != null && !clip.isEmpty()) {
                    clip = clip.replace("\r\n", "\n").replace("\r", "\n");
                    int cur = s0 + clip.length();
                    pendingEdit = new PythonEditorOps.EditResult(text.substring(0, s0) + clip + text.substring(s1), cur, cur, cur);
                }
                yield true;
            }
            default -> false;
        };
    }

    private void handleEditorKeys(
            AssemblyGraph.Node n,
            String text,
            Supplier<List<String>> blockIds,
            Consumer<String> onApply) {
        var io = ImGui.getIO();
        boolean ctrl = io.getKeyCtrl();
        boolean primary = primaryMod(io);
        boolean shift = io.getKeyShift();
        boolean alt = io.getKeyAlt();

        if (acOpen) {
            if (ImGui.isKeyPressed(ImGuiKey.Escape)) {
                acOpen = false;
                return;
            }
            if (ImGui.isKeyPressed(ImGuiKey.DownArrow) && acContext != null && !acContext.items().isEmpty()) {
                acIndex = (acIndex + 1) % acContext.items().size();
                savedNavCursor = cursorPos;
                return;
            }
            if (ImGui.isKeyPressed(ImGuiKey.UpArrow) && acContext != null && !acContext.items().isEmpty()) {
                int sz = acContext.items().size();
                acIndex = (acIndex - 1 + sz) % sz;
                savedNavCursor = cursorPos;
                return;
            }
        }

        if (ctrl && ImGui.isKeyPressed(ImGuiKey.Space)) {
            refreshAutoComplete(text, cursorPos, true, blockIds.get());
            return;
        }
        if (primary && ImGui.isKeyPressed(ImGuiKey.Slash)) {
            pendingEdit = PythonEditorOps.toggleComments(text, selStart, selEnd);
            return;
        }
        if (primary && ImGui.isKeyPressed(ImGuiKey.D)) {
            pendingEdit = PythonEditorOps.duplicateSelectionOrLine(text, selStart, selEnd);
            return;
        }
        if (alt && ImGui.isKeyPressed(ImGuiKey.UpArrow)) {
            pendingEdit = PythonEditorOps.moveLines(text, selStart, selEnd, -1);
            return;
        }
        if (alt && ImGui.isKeyPressed(ImGuiKey.DownArrow)) {
            pendingEdit = PythonEditorOps.moveLines(text, selStart, selEnd, 1);
            return;
        }
        if (primary && ImGui.isKeyPressed(ImGuiKey.F)) {
            findOpen = true;
            findFocusPending = true;
            return;
        }
        if (primary && ImGui.isKeyPressed(ImGuiKey.H)) {
            findOpen = true;
            replaceOpen = true;
            findFocusPending = true;
            return;
        }
        if (alt && ImGui.isKeyPressed(ImGuiKey.E)) {
            popOutOpen = !popOutOpen;
            popOutNodeId = n.id;
            return;
        }
        if (ImGui.isKeyPressed(ImGuiKey.Backspace) && selStart == selEnd) {
            PythonEditorOps.EditResult back = PythonEditorOps.smartBackspace(text, cursorPos);
            if (back != null) {
                // ImGui will also delete 1 char; cancel by passing full target text + compensating?
                // Even simpler: let ImGui's single-char backspace delete 1 char, OR apply full edit on next frame.
                // Actually: ImGui deletes 1 char before CallbackAlways runs! If smartBackspace removes N chars (e.g. 4 spaces),
                // let's only trigger when col >= 2 or empty pair so after ImGui deletes 1, we replace with exact `back.text()`.
                pendingEdit = back;
            }
        }
    }

    private void drawFindBar(AssemblyGraph.Node n, String text, Consumer<String> onApply) {
        float sc = Ui.s();
        ImGui.beginChild("##py-findbar", 0, (replaceOpen ? 56 : 30) * sc, true, ImGuiWindowFlags.NoScrollbar);
        if (findFocusPending) {
            ImGui.setKeyboardFocusHere();
            findFocusPending = false;
        }
        ImGui.setNextItemWidth(160 * sc);
        boolean enterNext = ImGui.inputTextWithHint("##py-find-q", "Find...", findQuery, ImGuiInputTextFlags.EnterReturnsTrue);
        List<PythonEditorOps.Match> matches = PythonEditorOps.findMatches(text, findQuery.get(), findMatchCase);
        if (findActiveIdx >= matches.size()) findActiveIdx = 0;

        ImGui.sameLine();
        if (ImGui.smallButton("Prev") && !matches.isEmpty()) {
            findActiveIdx = (findActiveIdx - 1 + matches.size()) % matches.size();
            jumpToMatch(matches.get(findActiveIdx));
        }
        ImGui.sameLine();
        if ((ImGui.smallButton("Next") || enterNext) && !matches.isEmpty()) {
            findActiveIdx = (findActiveIdx + 1) % matches.size();
            jumpToMatch(matches.get(findActiveIdx));
        }
        ImGui.sameLine();
        if (ImGui.smallButton(findMatchCase ? "Aa [on]" : "Aa")) findMatchCase = !findMatchCase;
        Ui.tooltip("Match case");
        ImGui.sameLine();
        ImGui.textDisabled(matches.isEmpty() ? (findQuery.isEmpty() ? "" : "0 matches") : (findActiveIdx + 1) + "/" + matches.size());
        ImGui.sameLine();
        if (ImGui.smallButton(replaceOpen ? "Replace [-]" : "Replace [+]")) replaceOpen = !replaceOpen;
        ImGui.sameLine();
        if (ImGui.smallButton("x##close-find")) findOpen = false;

        if (replaceOpen) {
            ImGui.setNextItemWidth(160 * sc);
            ImGui.inputTextWithHint("##py-rep-q", "Replace with...", replaceQuery);
            ImGui.sameLine();
            if (ImGui.smallButton("Replace") && !matches.isEmpty()) {
                PythonEditorOps.Match m = matches.get(findActiveIdx);
                String rep = replaceQuery.get();
                String next = text.substring(0, m.start()) + rep + text.substring(m.end());
                int cur = m.start() + rep.length();
                buffer.set(next, true);
                pendingEdit = new PythonEditorOps.EditResult(next, cur, cur, cur);
                syntaxError = checkSyntax(next);
                commit(n, next, onApply);
            }
            ImGui.sameLine();
            if (ImGui.smallButton("Replace All") && !matches.isEmpty()) {
                String next = PythonEditorOps.replaceAll(text, findQuery.get(), replaceQuery.get(), findMatchCase);
                buffer.set(next, true);
                pendingEdit = new PythonEditorOps.EditResult(next, 0, 0, 0);
                syntaxError = checkSyntax(next);
                commit(n, next, onApply);
                setStatus("Replaced " + matches.size() + " occurrence(s)");
            }
        }
        ImGui.endChild();
    }

    private void jumpToMatch(PythonEditorOps.Match m) {
        pendingEdit = new PythonEditorOps.EditResult(buffer.get().replace("\r", ""), m.end(), m.start(), m.end());
        scrollToCursor = true;
    }

    private void drawAutocompletePopup(String text, float caretX, float caretY, float lineH, float sc) {
        var vp = ImGui.getMainViewport();
        float popW = 360 * sc;
        int visibleRows = Math.min(8, acContext.items().size());
        float rowH = ImGui.getTextLineHeightWithSpacing() + 2 * sc;
        float popH = visibleRows * rowH + 34 * sc;

        float x = Math.min(caretX, vp.getPosX() + vp.getSizeX() - popW - 8 * sc);
        float y = caretY + lineH + 2 * sc;
        if (y + popH > vp.getPosY() + vp.getSizeY() - 8 * sc) {
            y = Math.max(vp.getPosY() + 8 * sc, caretY - popH - 2 * sc);
        }

        ImGui.setNextWindowPos(x, y, ImGuiCond.Always);
        ImGui.setNextWindowSize(popW, 0, ImGuiCond.Always);
        ImGui.pushStyleColor(ImGuiCol.WindowBg, Ui.c(MubTheme.PANEL, 0.98f));
        ImGui.pushStyleColor(ImGuiCol.Border, Ui.c(MubTheme.ACCENT));
        int flags = ImGuiWindowFlags.NoTitleBar | ImGuiWindowFlags.NoResize | ImGuiWindowFlags.NoMove
                | ImGuiWindowFlags.NoSavedSettings | ImGuiWindowFlags.NoFocusOnAppearing;
        if (ImGui.begin("##py-autocomplete", flags)) {
            int maxShow = Math.min(8, acContext.items().size());
            int start = Math.max(0, Math.min(acIndex - maxShow + 1, acContext.items().size() - maxShow));
            for (int i = start; i < start + maxShow; i++) {
                PythonCompletion.Item it = acContext.items().get(i);
                boolean sel = i == acIndex;
                String tag = kindTag(it.kind());
                int tagCol = kindColor(it.kind());
                ImGui.textColored(tagCol, tag);
                ImGui.sameLine(46 * sc);
                if (ImGui.selectable(it.label() + "##ac-" + i, sel)) {
                    acPopupClicked = true;
                    pendingEdit = applyCompletionEdit(text, acContext, i);
                    acOpen = false;
                }
                if (it.signature() != null && !it.signature().isEmpty()) {
                    ImGui.sameLine(180 * sc);
                    ImGui.textDisabled(Ui.fitEnd(it.signature(), popW - 190 * sc));
                }
            }
            PythonCompletion.Item current = acContext.items().get(Math.clamp(acIndex, 0, acContext.items().size() - 1));
            if (current.doc() != null && !current.doc().isEmpty()) {
                ImGui.separator();
                ImGui.textWrapped(current.doc());
            }
        }
        ImGui.end();
        ImGui.popStyleColor(2);
    }

    private void drawCalltipOverlay(PythonCompletion.Calltip tip, float caretX, float caretY, float lineH, float sc) {
        var vp = ImGui.getMainViewport();
        float x = Math.min(caretX, vp.getPosX() + vp.getSizeX() - 340 * sc);
        float y = Math.max(vp.getPosY() + 6 * sc, caretY - lineH * 2.2f);
        ImGui.setNextWindowPos(x, y, ImGuiCond.Always);
        ImGui.pushStyleColor(ImGuiCol.WindowBg, Ui.c(MubTheme.PANEL, 0.96f));
        ImGui.pushStyleColor(ImGuiCol.Border, Ui.c(MubTheme.BORDER_HI));
        int flags = ImGuiWindowFlags.NoTitleBar | ImGuiWindowFlags.NoResize | ImGuiWindowFlags.NoMove
                | ImGuiWindowFlags.NoSavedSettings | ImGuiWindowFlags.NoFocusOnAppearing | ImGuiWindowFlags.AlwaysAutoResize
                | ImGuiWindowFlags.NoInputs;
        if (ImGui.begin("##py-calltip", flags)) {
            MubTheme.push(MubTheme.mono());
            ImGui.textColored(SYNTAX_COLOR_FUNCTION, tip.signature());
            ImGui.popFont();
            if (tip.doc() != null && !tip.doc().isEmpty()) {
                ImGui.textDisabled(tip.doc() + "   (arg " + (tip.activeArg() + 1) + ")");
            }
        }
        ImGui.end();
        ImGui.popStyleColor(2);
    }

    private void drawStatusBar(String text, int errLine, GraphEvaluator.NodeError runtimeError, boolean modified) {
        ImGui.textDisabled("Ln " + lastCursorLine + ", Col " + (lastCursorCol + 1));
        ImGui.sameLine();
        if (modified) {
            ImGui.textColored(rgba(0xFF, 0xC8, 0x57, 0xFF), "Modified");
            ImGui.sameLine();
        }
        String errMsg = runtimeError != null ? runtimeError.reason : syntaxError;
        if (errMsg != null) {
            ImGui.pushStyleColor(ImGuiCol.Text, rgba(0xFF, 0x6B, 0x6B, 0xFF));
            if (ImGui.smallButton(Ui.fitEnd(errMsg, Math.max(120, ImGui.getContentRegionAvailX())) + "##err-jump") && errLine >= 1) {
                int target = PythonEditorOps.lineStart(text, errLine);
                pendingEdit = new PythonEditorOps.EditResult(text, target, target, target);
                scrollToCursor = true;
            }
            ImGui.popStyleColor();
            Ui.tooltip(errMsg + (errLine >= 1 ? "\nClick to jump to line " + errLine : ""));
        } else if (!statusNote.isEmpty() && System.currentTimeMillis() < statusNoteUntilMs) {
            ImGui.textColored(SYNTAX_COLOR_BLOCK_ID, statusNote);
        } else {
            ImGui.textColored(SYNTAX_COLOR_BLOCK_ID, "OK");
        }
    }

    private void drawOutputConsole(AssemblyGraph.Node n, GraphEvaluator.NodeError runtimeError, float sc, boolean isPopOut) {
        String printed = PythonNode.printed(n.id);
        String errText = runtimeError != null ? runtimeError.reason : "";
        if (printed.isEmpty() && errText.isEmpty()) return;

        ImGui.textDisabled("Output");
        if (!printed.isEmpty()) {
            ImGui.sameLine();
            if (ImGui.smallButton("Copy##py-out-copy-" + (isPopOut ? "pop" : "in"))) {
                ImGui.setClipboardText(printed);
                setStatus("Copied output");
            }
        }
        float maxH = isPopOut ? 140 * sc : 140 * sc;
        long lines = printed.lines().count() + (errText.isEmpty() ? 0 : 2) + 1;
        float h = Math.min(maxH, Math.max(44 * sc, lines * ImGui.getTextLineHeightWithSpacing()));
        MubTheme.push(MubTheme.mono());
        ImGui.beginChild(isPopOut ? "##py-out-pop" : "##py-out-in", 0, h, true);
        if (!printed.isEmpty()) {
            ImGui.textUnformatted(printed.length() > 8000 ? printed.substring(0, 8000) + "\n..." : printed);
        }
        if (!errText.isEmpty()) {
            ImGui.textColored(rgba(0xFF, 0x6B, 0x6B, 0xFF), errText);
        }
        ImGui.endChild();
        ImGui.popFont();
    }

    private static void drawApiReference() {
        ImGui.textDisabled("Vitruvius Python SOP Quick Reference");
        ImGui.separator();
        ImGui.textWrapped("""
                Globals:
                  geo      output Geometry (writable copy of geo1)
                  geo1     Input 1 Geometry (read-only)
                  geo2     Input 2 Geometry (read-only)
                  a, b, c  float/int inputs; seed (int)
                Geometry methods:
                  geo.set(x, y, z, block)
                  geo.get(x, y, z) -> str | None
                  geo.has(x, y, z) -> bool
                  geo.remove(x, y, z)
                  geo.fill(x1,y1,z1, x2,y2,z2, block)
                  geo.clear() | geo.count() | geo.copy()
                  geo.blocks() -> [(x,y,z,block), ...]
                  geo.positions() -> [(x,y,z), ...]
                  geo.bounds() -> (x0,y0,z0,x1,y1,z1)
                  geo.merge(other, dx=0, dy=0, dz=0)
                  geo.group(name) | geo.add_to_group(name,x,y,z)
                  new_geo() -> empty Geometry
                Helpers:
                  noise(x, y, z, scale=16, seed=0, octaves=1)
                  hash(x, y, z=0, w=0)
                  import math, random
                Shortcuts:
                  Ctrl+Enter   Run script
                  Ctrl+Space   Autocomplete
                  Tab / S-Tab  Indent / Dedent (or accept)
                  Ctrl+/       Toggle comment
                  Ctrl+D       Duplicate line / selection
                  Alt+Up/Down  Move line(s)
                  Ctrl+F / H   Find / Replace
                  Alt+E        Pop-out editor""");
    }

    private void commit(AssemblyGraph.Node n, String text, Consumer<String> onApply) {
        String normalized = text.replace("\r", "");
        String python = PythonNode.unwrapGraphScript(normalized);
        if (!python.equals(normalized)) {
            normalized = python;
            buffer.set(python, true);
            setStatus("Pasted graph script: kept only its Python code");
        }
        loadedCode = normalized;
        syntaxError = checkSyntax(normalized);
        onApply.accept(normalized);
    }

    private void refreshAutoComplete(String text, int pos, boolean explicit, List<String> blockIds) {
        PythonCompletion.Context ctx = PythonCompletion.complete(text, pos, explicit, blockIds);
        if (ctx.items().isEmpty()) {
            acOpen = false;
            acContext = null;
        } else if (explicit || ctx.autoTrigger()) {
            acContext = ctx;
            acOpen = true;
            acIndex = 0;
        } else {
            acOpen = false;
        }
    }

    private PythonEditorOps.EditResult applyCompletionEdit(String text, PythonCompletion.Context ctx, int idx) {
        PythonCompletion.Item item = ctx.items().get(Math.clamp(idx, 0, ctx.items().size() - 1));
        String insert = item.insertText();
        int tail = ctx.replaceEnd();
        boolean nextIsParen = tail < text.length() && text.charAt(tail) == '(';
        int cursorAdvance = insert.length();
        if ((item.kind() == PythonCompletion.Kind.METHOD || item.kind() == PythonCompletion.Kind.FUNCTION) && !nextIsParen) {
            boolean zeroArg = item.signature() != null && item.signature().contains(item.label() + "()");
            insert = insert + "()";
            cursorAdvance = zeroArg ? insert.length() : insert.length() - 1;
        }
        String next = text.substring(0, ctx.replaceStart()) + insert + text.substring(tail);
        int cur = ctx.replaceStart() + cursorAdvance;
        return new PythonEditorOps.EditResult(next, cur, cur, cur);
    }

    private void openExternalEditor(AssemblyGraph.Node n, String text) {
        try {
            String shortId = n.id.length() > 8 ? n.id.substring(0, 8) : n.id;
            Path temp = Files.createTempDirectory("vitruvius-py-").resolve("node-" + shortId + ".py");
            Files.writeString(temp, text);
            externalFile = temp;
            externalNodeId = n.id;
            externalMtime = Files.getLastModifiedTime(temp);
            launchFile(temp);
            setStatus("Opened " + temp.getFileName());
        } catch (IOException e) {
            setStatus("External failed: " + e.getMessage());
        }
    }

    private static void launchFile(Path file) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Desktop.getDesktop().open(file.toFile());
                return;
            }
        } catch (Throwable ignored) {}
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        try {
            if (os.contains("win")) new ProcessBuilder("cmd", "/c", "start", "", file.toString()).start();
            else if (os.contains("mac")) new ProcessBuilder("open", file.toString()).start();
            else new ProcessBuilder("xdg-open", file.toString()).start();
        } catch (IOException ignored) {}
    }

    private void ensureTokenCache(String text) {
        if (Objects.equals(text, cachedTokenText)) return;
        cachedTokenText = text;
        String[] arr = text.split("\n", -1);
        cachedLines = List.of(arr);
        List<PythonSyntax.LineTokens> tokens = new ArrayList<>(arr.length);
        PythonSyntax.LineState state = PythonSyntax.LineState.NORMAL;
        int max = 40;
        for (String ln : arr) {
            if (ln.length() > max) max = ln.length();
            PythonSyntax.LineTokens lt = PythonSyntax.tokenizeLine(ln, state);
            tokens.add(lt);
            state = lt.endState();
        }
        cachedTokens = tokens;
        maxLineChars = max;
    }

    private static String checkSyntax(String code) {
        try {
            PyScript.check(code == null ? "" : code);
            return null;
        } catch (PyScript.PyError e) {
            return e.getMessage();
        }
    }

    private void setStatus(String note) {
        statusNote = note;
        statusNoteUntilMs = System.currentTimeMillis() + 3500;
    }

    private static void drawCharBox(
            ImDrawList dl, String text, int charPos, float textLeft, float textTop, float charW, float lineH, int fill, int border) {
        int ln = PythonEditorOps.lineOf(text, charPos) - 1;
        int col = PythonEditorOps.colOf(text, charPos);
        float x = textLeft + col * charW;
        float y = textTop + ln * lineH;
        dl.addRectFilled(x, y, x + charW, y + lineH, fill);
        dl.addRect(x, y, x + charW, y + lineH, border);
    }

    private static boolean isBracketChar(char c) {
        return c == '(' || c == ')' || c == '[' || c == ']' || c == '{' || c == '}';
    }

    private static int ImGuiFocusedFlagsRootAndChild() {
        return imgui.flag.ImGuiFocusedFlags.RootAndChildWindows;
    }

    private static int colorFor(PythonSyntax.TokenKind kind) {
        return switch (kind) {
            case KEYWORD -> SYNTAX_COLOR_KEYWORD;
            case BUILTIN -> SYNTAX_COLOR_BUILTIN;
            case FUNCTION -> SYNTAX_COLOR_FUNCTION;
            case METHOD -> SYNTAX_COLOR_METHOD;
            case STRING -> SYNTAX_COLOR_STRING;
            case BLOCK_ID -> SYNTAX_COLOR_BLOCK_ID;
            case FSTRING_EXPR -> SYNTAX_COLOR_FSTRING_EXPR;
            case NUMBER -> SYNTAX_COLOR_NUMBER;
            case COMMENT -> SYNTAX_COLOR_COMMENT;
            case OPERATOR -> SYNTAX_COLOR_OPERATOR;
            case DECORATOR -> SYNTAX_COLOR_DECORATOR;
            case PLAIN -> Ui.c(MubTheme.FG);
        };
    }

    private static String kindTag(PythonCompletion.Kind kind) {
        return switch (kind) {
            case METHOD -> "METH";
            case FUNCTION -> "FN";
            case GLOBAL -> "GLB";
            case MODULE -> "MOD";
            case KEYWORD -> "KW";
            case LOCAL -> "VAR";
            case BLOCK -> "BLK";
        };
    }

    private static int kindColor(PythonCompletion.Kind kind) {
        return switch (kind) {
            case METHOD -> SYNTAX_COLOR_METHOD;
            case FUNCTION -> SYNTAX_COLOR_FUNCTION;
            case GLOBAL -> SYNTAX_COLOR_BUILTIN;
            case MODULE -> SYNTAX_COLOR_FSTRING_EXPR;
            case KEYWORD -> SYNTAX_COLOR_KEYWORD;
            case LOCAL -> SYNTAX_COLOR_STRING;
            case BLOCK -> SYNTAX_COLOR_BLOCK_ID;
        };
    }
}
