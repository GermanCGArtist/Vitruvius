package dev.vitruvius.editor;

import dev.vitruvius.editor.core.ProjectNode;
import dev.vitruvius.editor.io.ProjectIo;
import dev.vitruvius.editor.io.ProjectLayout;
import dev.vitruvius.editor.sync.LiskovShare;
import dev.vitruvius.editor.sync.ShareCore;
import imgui.ImGui;
import imgui.flag.ImGuiHoveredFlags;
import imgui.flag.ImGuiKey;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** Opt-in test driver for the live editor. Input goes through ImGui's event queue on successive frames. */
public final class EditorUiTest {
    public enum Target {
        NEW, NAME, CREATE, CANCEL_NEW, OPEN, LOCAL_ENTRY, SHARED_ENTRY,
        ROW, RENAME_MENU, RENAME, CLOSE_MENU, FILTER, CLEAR, SHARE
    }

    private enum Flow {
        CREATE_CLICK, CREATE_ENTER, CREATE_KEYPAD, CANCEL_CLICK, CANCEL_ESCAPE,
        BLANK_CLICK, BLANK_ENTER, RENAME_ENTER, FILTER_CLEAR, REOPEN
    }

    private record Widget(float x, float y, boolean active, boolean hovered) {}
    private record Step(String label, BooleanSupplier ready) {}

    private static final String MODE = System.getProperty("vitruvius.uitest", "");
    private static final int VARIATIONS = 200;
    private static final int CASES = VARIATIONS * Flow.values().length;
    private static final int LIMIT = Math.clamp(Integer.getInteger("vitruvius.uitest.limit", CASES), 1, CASES);
    private static final String WORLD = "vitruvius-ui-test";
    private static final String ORIGINAL = "UI Test Original Folder";
    private static final String PUBLISHED = "UI Test Published Name";
    private static final String RUN = UUID.randomUUID().toString().substring(0, 8);
    private static final Map<Target, Widget> widgets = new EnumMap<>(Target.class);
    private static final ArrayDeque<Step> steps = new ArrayDeque<>();
    private static int completed;
    private static boolean requestedWorld, started, finished;
    private static long deadline;
    private static EditorSession session;
    private static String caseLabel = "startup";
    private static ProjectNode project;
    private static UUID projectId;
    private static Path directory;
    private static String observed = "";

    private EditorUiTest() {}

    public static void tick(Minecraft mc) {
        if (MODE.isEmpty() || finished) return;
        try {
            if (deadline == 0) extendDeadline(180);
            check(System.nanoTime() < deadline, "timed out waiting for " + (steps.isEmpty() ? "editor" : steps.peek().label())
                    + "; rendered controls: " + observed);
            if (mc.level == null) {
                if (MODE.equals("local") && !requestedWorld && mc.gui.screen() instanceof TitleScreen) {
                    requestedWorld = true;
                    EditorSelfTest.openWorld(mc, WORLD);
                }
                return;
            }
            if (mc.gui.screen() == null && !EditorMode.isActive()) EditorMode.enter(mc);
        } catch (RuntimeException e) {
            fail(e);
        }
    }

    public static void item(Target target) {
        if (MODE.isEmpty() || finished || !ImGui.isItemVisible()) return;
        widgets.put(target, new Widget(ImGui.getItemRectMinX() + ImGui.getItemRectSizeX() / 2,
                ImGui.getItemRectMinY() + ImGui.getItemRectSizeY() / 2, ImGui.isItemActive(),
                ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)));
    }

    public static void projectItem(Target target, UUID id) {
        if (id.equals(projectId)) item(target);
    }

    public static void entryItem(Target target, String path) {
        if (target == Target.LOCAL_ENTRY && directory != null && directory.getFileName().toString().equals(path)
                || target == Target.SHARED_ENTRY && ShareCore.repoPath(PUBLISHED).equals(path)) item(target);
    }

    static void frame(EditorSession s) {
        if (MODE.isEmpty() || finished) return;
        try {
            session = s;
            if (!started) {
                started = true;
                switch (MODE) {
                    case "local" -> nextCase();
                    case "publish" -> publishCase();
                    case "receive" -> receiveCase();
                    default -> throw new IllegalStateException("unknown vitruvius.uitest mode " + MODE);
                }
            }
            Step step = steps.peek();
            if (step != null && step.ready().getAsBoolean()) {
                steps.remove();
                extendDeadline(MODE.equals("receive") ? 90 : 30);
            }
            if (step != null && step == steps.peek() && deadline - System.nanoTime() < 2_000_000_000L) observed = widgets.toString()
                    + " mouse=(" + ImGui.getMousePosX() + ", " + ImGui.getMousePosY() + ")";
        } catch (RuntimeException e) {
            fail(e);
        } finally {
            widgets.clear();
        }
    }

    private static void nextCase() {
        if (completed == LIMIT) {
            pass();
            return;
        }
        Flow flow = Flow.values()[completed % Flow.values().length];
        int variation = completed / Flow.values().length;
        String base = switch (variation % 5) {
            case 0 -> "Bridge";
            case 1 -> "North tower";
            case 2 -> "Crème";
            case 3 -> "Plan (East) + West";
            default -> "Tower äöü";
        };
        String name = base + " " + RUN + "-" + variation;
        String typed = variation % 2 == 0 ? name : "  " + name + "  ";
        caseLabel = (completed + 1) + "/" + LIMIT + " " + flow + " " + name;
        List<UUID> before = openProjects();
        openNew();
        switch (flow) {
            case CANCEL_CLICK, CANCEL_ESCAPE -> {
                type(typed);
                if (flow == Flow.CANCEL_CLICK) click(Target.CANCEL_NEW);
                else key(ImGuiKey.Escape);
                verifyNoCreation(before);
            }
            case BLANK_CLICK, BLANK_ENTER -> {
                type("   ");
                if (flow == Flow.BLANK_CLICK) click(Target.CREATE);
                else key(ImGuiKey.Enter);
                doStep("verify blank submission", () -> {
                    check(session.popupOpen && widgets.containsKey(Target.NAME), "blank submission closed the dialog");
                    check(before.equals(openProjects()), "blank submission created a project");
                });
                click(Target.CANCEL_NEW);
                verifyNoCreation(before);
            }
            default -> {
                type(typed);
                switch (flow) {
                    case CREATE_ENTER -> key(ImGuiKey.Enter);
                    case CREATE_KEYPAD -> key(ImGuiKey.KeypadEnter);
                    default -> click(Target.CREATE);
                }
                verifyCreation(before, name);
                switch (flow) {
                    case RENAME_ENTER -> rename(name + " revised");
                    case FILTER_CLEAR -> {
                        click(Target.FILTER);
                        type("nonmatching-" + RUN);
                        doStep("verify filter", () -> {
                            check(session.tree.search().equals("nonmatching-" + RUN), "filter did not update");
                            check(!widgets.containsKey(Target.ROW), "nonmatching project is still visible");
                        });
                        click(Target.CLEAR);
                        doStep("verify clear", () -> check(session.tree.search().isEmpty(), "clear did not reset the filter"));
                        waitFor("project row returns", () -> widgets.containsKey(Target.ROW));
                    }
                    case REOPEN -> {
                        click(Target.ROW, 1);
                        click(Target.CLOSE_MENU);
                        doStep("verify closed project", () -> check(session.scene().byId(projectId) == null, "project is still open"));
                        click(Target.OPEN);
                        click(Target.LOCAL_ENTRY);
                        doStep("verify reopened project", () -> {
                            check(session.scene().byId(projectId) instanceof ProjectNode p && name.equals(p.name()),
                                    "reopened project lost its name or identity");
                        });
                    }
                    default -> { }
                }
                doStep("remove fixture", EditorUiTest::removeFixture);
            }
        }
        doStep("record result", () -> {
            System.out.println("VITUI OK " + caseLabel);
            completed++;
            nextCase();
        });
    }

    private static void publishCase() {
        caseLabel = "publish renamed project";
        List<UUID> before = openProjects();
        waitFor("Liskov connected", () -> LiskovShare.get().connected());
        openNew();
        type(ORIGINAL);
        click(Target.CREATE);
        verifyCreation(before, ORIGINAL);
        rename(PUBLISHED);
        click(Target.ROW, 1);
        click(Target.SHARE);
        waitFor("server acknowledges renamed project", () -> {
            if (!(session.scene().byId(projectId) instanceof ProjectNode shared) || shared.sync() != ProjectNode.Sync.SHARED) return false;
            Path dir = session.projects().projectDir(shared);
            check(dir.getFileName().toString().equals(PUBLISHED), "server folder used " + dir.getFileName());
            check(PUBLISHED.equals(shared.name()), "shared copy lost the display name");
            return ShareCore.readBase(dir) != null;
        });
        doStep("record publication", EditorUiTest::pass);
    }

    private static void receiveCase() {
        caseLabel = "find and open renamed project from another client";
        waitFor("Liskov connected", () -> LiskovShare.get().connected());
        click(Target.OPEN);
        click(Target.SHARED_ENTRY);
        waitFor("shared project opens with published name", () -> session.scene().projects().stream()
                .anyMatch(p -> p.sync() == ProjectNode.Sync.SHARED && PUBLISHED.equals(p.name())));
        doStep("record download", EditorUiTest::pass);
    }

    private static void openNew() {
        click(Target.NEW);
        waitFor("name field focused", () -> active(Target.NAME));
    }

    private static void verifyNoCreation(List<UUID> before) {
        waitFor("verify cancellation", () -> {
            check(before.equals(openProjects()), "cancelled dialog created a project");
            return !widgets.containsKey(Target.NAME);
        });
    }

    private static void verifyCreation(List<UUID> before, String name) {
        doStep("verify new project", () -> {
            var added = session.scene().projects().stream().filter(p -> !before.contains(p.id())).toList();
            check(added.size() == 1, "expected one new project, got " + added.size());
            project = added.getFirst();
            projectId = project.id();
            directory = session.projects().projectDir(project);
            check(name.equals(project.name()), "expected [" + name + "] but got [" + project.name() + "]");
            check(project.active() && projectId.equals(session.selection.active()), "new project is not active and selected");
            check(savedName().equals(name), "project file lost the entered name");
        });
    }

    private static void rename(String name) {
        click(Target.ROW, 1);
        click(Target.RENAME_MENU);
        waitFor("inline rename focused", () -> active(Target.RENAME));
        type(name);
        key(ImGuiKey.Enter);
        doStep("verify renamed project", () -> check(name.equals(project.name()), "inline rename gave [" + project.name() + "]"));
    }

    private static String savedName() {
        try {
            return ProjectIo.read(ProjectLayout.projectFile(directory)).name();
        } catch (IOException e) {
            throw new IllegalStateException("cannot read test project " + directory, e);
        }
    }

    private static void removeFixture() {
        check(session.projects().close(projectId), "cannot close test project");
        try {
            Files.delete(ProjectLayout.saveFile(directory));
            Files.delete(ProjectLayout.filesDir(directory));
            // The project manager may leave hidden metadata. Keep it in the disposable test profile.
        } catch (IOException e) {
            throw new IllegalStateException("cannot remove fixture " + directory, e);
        }
        project = null;
        projectId = null;
        directory = null;
    }

    private static List<UUID> openProjects() {
        return session.scene().projects().stream().map(ProjectNode::id).toList();
    }

    private static boolean active(Target target) {
        Widget w = widgets.get(target);
        return w != null && w.active();
    }

    private static void click(Target target) {
        click(target, 0);
    }

    private static void click(Target target, int button) {
        waitFor("press " + target, () -> {
            Widget w = widgets.get(target);
            if (w == null) return false;
            ImGui.getIO().addMousePosEvent(w.x(), w.y());
            if (!w.hovered()) return false;
            ImGui.getIO().addMouseButtonEvent(button, true);
            return true;
        });
        doStep("release " + target, () -> {
            Widget w = widgets.get(target);
            if (w != null) ImGui.getIO().addMousePosEvent(w.x(), w.y());
            ImGui.getIO().addMouseButtonEvent(button, false);
        });
    }

    private static void type(String text) {
        doStep("type " + text, () -> text.codePoints().forEach(ImGui.getIO()::addInputCharacter));
    }

    private static void key(int key) {
        doStep("press key " + key, () -> ImGui.getIO().addKeyEvent(key, true));
        doStep("release key " + key, () -> ImGui.getIO().addKeyEvent(key, false));
    }

    private static void waitFor(String label, BooleanSupplier ready) {
        steps.add(new Step(label, ready));
    }

    private static void doStep(String label, Runnable action) {
        waitFor(label, () -> {
            action.run();
            return true;
        });
    }

    private static void extendDeadline(int seconds) {
        deadline = System.nanoTime() + seconds * 1_000_000_000L;
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }

    private static void pass() {
        finished = true;
        System.out.println("VITUI PASS " + MODE + (MODE.equals("local") ? " " + completed + "/" + LIMIT : ""));
    }

    private static void fail(RuntimeException e) {
        finished = true;
        System.out.println("VITUI FAIL " + MODE + " " + caseLabel + ": " + e);
    }
}
