package dev.vitruvius.editor;

import dev.vitruvius.editor.core.ProjectNode;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.cam.EditorCamera;
import dev.vitruvius.editor.assets.AssetPlacer;
import dev.vitruvius.editor.mc.Picking;
import dev.vitruvius.editor.view.Workspaces;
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
        ROW, RENAME_MENU, RENAME, CLOSE_MENU, FILTER, CLEAR, SHARE,
        WORKSPACE_LAYOUT, WORKSPACE_ASSEMBLY, WORKSPACE_ASSETS, WORKSPACE_PLANNING, WORKSPACE_TERRAIN, WORKSPACE_VERIFY,
        ROADS, HIGHWAY, WIDTH, ASSET_FIXTURE, PLACE_FIXTURE, WINDOWS, RESET_LAYOUT, RESTORE_LAYOUT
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
    private static ProjectNode foreground, background;
    private static UUID frontObject, backObject;
    private static Vec3i backgroundAt;
    private static UUID distantObject;
    private static int assemblyNodes;
    private static String assemblyCamera;
    private static final String FIXTURE = "Workspace fixture.litematic";
    private static final String LAYOUT_DOCK = "workspace.LAYOUT.default.dock";

    private EditorUiTest() {}

    public static void configureScreenshots() {
        if (MODE.equals("workspaces") && Boolean.getBoolean("vitruvius.uitest.screenshots")) {
            // Minecraft sets headless mode in Main. Only the dedicated graphical test needs desktop capture.
            System.setProperty("java.awt.headless", "false");
        }
    }

    public static void tick(Minecraft mc) {
        if (MODE.isEmpty() || finished) return;
        try {
            if (deadline == 0) extendDeadline(180);
            check(System.nanoTime() < deadline, "timed out waiting for " + (steps.isEmpty() ? "editor" : steps.peek().label())
                    + "; rendered controls: " + observed);
            if (mc.level == null) {
                if (!MODE.equals("publish") && !MODE.equals("receive") && !requestedWorld && mc.gui.screen() instanceof TitleScreen) {
                    requestedWorld = true;
                    String world = MODE.equals("recoveryRead") ? WORLD + "-restarted" : WORLD;
                    EditorSelfTest.openWorld(mc, System.getProperty("vitruvius.uitest.world", world));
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
                    case "nodes" -> nodeCases();
                    case "highway" -> highwayCases();
                    case "local" -> nextCase();
                    case "workspaces" -> workspaceCases();
                    case "advanced" -> advancedCases();
                    case "splines" -> {
                        doStep("a project to place into", () -> session.projects().newProject("Splines", Vec3i.ZERO));
                        dev.vitruvius.editor.workbench.SplineUiTest.add(s, EditorKeys.lookup(), (label, ready) -> waitFor(label, () -> { caseLabel = label; return ready.getAsBoolean(); }));
                        doStep("spline pass", EditorUiTest::pass);
                    }
                    case "recoveryWrite" -> prepareRecovery();
                    case "recoveryRead" -> verifyRecovery();
                    case "publish" -> publishCase();
                    case "receive" -> receiveCase();
                    default -> throw new IllegalStateException("unknown vitruvius.uitest mode " + MODE);
                }
            }
            Step step = steps.peek();
            if (MODE.equals("highway") && step != null && !caseLabel.equals(step.label())) {
                caseLabel = step.label();
                System.out.println("VITROAD " + caseLabel);
            }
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

    private static void advancedCases() {
        caseLabel = "scoped selection, snapping, undo, and interactive placement";
        doStep("create overlapping project scopes", () -> {
            var player = Minecraft.getInstance().player;
            backgroundAt = new Vec3i(player.getBlockX(), player.getBlockY() + 4, player.getBlockZ() + 5);
            background = session.projects().newProject("Background", Vec3i.ZERO);
            foreground = session.projects().newProject("Foreground", Vec3i.ZERO);
            var blocks = dev.vitruvius.schematic.BlockPaletteGrid.builder(2, 1, 1);
            blocks.set(0, 0, 0, "minecraft:stone");
            blocks.set(1, 0, 0, "minecraft:oak_stairs[facing=east,half=bottom,shape=straight,waterlogged=false]");
            try {
                dev.vitruvius.schematic.LitematicCodec.write(
                        dev.vitruvius.schematic.Schematic.singleRegion("Workspace fixture", "Vitruvius", blocks.build()),
                        session.schematicsDir().resolve(FIXTURE));
            } catch (IOException e) {
                throw new IllegalStateException("Could not write scoped test fixture", e);
            }
            session.showProject(background, false);
            backObject = AssetPlacer.place(session, FIXTURE, backgroundAt);
            session.showProject(foreground, false);
            frontObject = AssetPlacer.place(session, FIXTURE, backgroundAt.add(new Vec3i(0, 0, 5)));
            check(backObject != null && frontObject != null, "failed to place the scoped test objects");
            var camera = EditorCamera.get();
            camera.restore(new EditorCamera.View(backgroundAt.x() + .5, backgroundAt.y() + .5,
                    backgroundAt.z() + 5.5, 15, 0, 0, false));
            var original = camera.view();
            session.showProject(background, false);
            check(camera.view().equals(original), "single project click moved the camera");
            check(backObject.equals(session.selection.active()), "background selection was not restored");
            session.showProject(foreground, false);
            check(frontObject.equals(session.selection.active()), "foreground selection was not restored");
            session.showProject(null, false);
            check(frontObject.equals(session.selection.active()), "All discarded the current selection");
            session.selection.add(backObject);
            check(session.actions.move(new Vec3i(1, 0, 0)), "explicit cross-project move was refused");
            check(session.actions.undo(), "cross-project move did not undo");
            session.showProject(foreground, false);
            check(session.selection.ids().equals(List.of(frontObject)), "selection escaped the project scope");
        });
        waitFor("composed inactive surface", () -> "minecraft:stone".equals(dev.vitruvius.scene.LiveScene.shared()
                .blockStateAt(backgroundAt.x(), backgroundAt.y(), backgroundAt.z())));
        doStep("pick through inactive voxels and snap to their face", () -> {
            var game = Minecraft.getInstance();
            double x = game.getWindow().getScreenWidth() / 2.0, y = game.getWindow().getScreenHeight() / 2.0;
            var hit = Picking.pickAt(session, game, x, y);
            check(frontObject.equals(hit.owner()) && !hit.cycle().contains(backObject), "inactive geometry intercepted picking");
            check(session.surfaceBlockAt(x, y).equals(backgroundAt.add(new Vec3i(0, 0, -1))),
                    "placement did not snap to the front of inactive geometry");
        });
        click(Target.WORKSPACE_ASSETS);
        click(Target.ASSET_FIXTURE);
        click(Target.PLACE_FIXTURE);
        waitFor("placement preview in Layout", () -> session.workspaces.active() == Workspaces.Kind.LAYOUT
                && FIXTURE.equals(session.libraryAssetToPlace));
        doStep("cancel the preview without adding an object", () -> {
            int before = foreground.children().size();
            check(session.libraryPlacementKey(org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE), "Escape did not consume placement");
            check(foreground.children().size() == before && session.libraryAssetToPlace == null, "cancel committed an asset");
        });
        click(Target.WORKSPACE_ASSETS);
        click(Target.PLACE_FIXTURE);
        waitFor("second placement preview", () -> session.workspaces.active() == Workspaces.Kind.LAYOUT
                && FIXTURE.equals(session.libraryAssetToPlace));
        doStep("confirm a rotated and mirrored placement once", () -> {
            int before = foreground.children().size();
            var backgroundTransform = session.scene().byId(backObject).localTransform();
            session.libraryPlacementKey(org.lwjgl.glfw.GLFW.GLFW_KEY_R);
            session.libraryPlacementKey(org.lwjgl.glfw.GLFW.GLFW_KEY_M);
            Vec3i position = backgroundAt.add(new Vec3i(0, 0, -1));
            session.confirmLibraryPlacement(position);
            session.confirmLibraryPlacement(position);
            check(foreground.children().size() == before + 1, "confirm did not add exactly one active-project object");
            var placed = session.scene().byId(session.selection.active());
            check(placed.localTransform().pos().equals(position), "placement did not use the snapped coordinate");
            check(placed.localTransform().rot() != dev.vitruvius.editor.core.Rot.NONE
                    && placed.localTransform().mirror() != dev.vitruvius.editor.core.Mirror.NONE, "placement lost rotation or mirror");
            check(session.scene().byId(backObject).localTransform().equals(backgroundTransform), "snapping modified the reference");
            check(session.actions.undo() && foreground.children().size() == before, "placement did not undo");
        });
        doStep("set a reversed stair in the world", () -> {
            var game = Minecraft.getInstance();
            var server = game.getSingleplayerServer();
            var pos = new net.minecraft.core.BlockPos(backgroundAt.x() + 1, backgroundAt.y(), backgroundAt.z());
            var reversed = net.minecraft.world.level.block.Blocks.OAK_STAIRS.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.StairBlock.FACING, net.minecraft.core.Direction.WEST);
            server.execute(() -> server.overworld().setBlockAndUpdate(pos, reversed));
        });
        waitFor("client receives reversed stair", () -> {
            var pos = new net.minecraft.core.BlockPos(backgroundAt.x() + 1, backgroundAt.y(), backgroundAt.z());
            return Minecraft.getInstance().level.getBlockState(pos).is(net.minecraft.world.level.block.Blocks.OAK_STAIRS);
        });
        doStep("count one correction and zero replacement stairs", () -> {
            var job = new dev.vitruvius.editor.plan.PlanJob(dev.vitruvius.editor.mc.Reconciler.core(), List.of(background), true);
            check(job.step(100_000_000L), "small verification did not finish");
            var stairs = job.result().stream().filter(line -> line.id().equals("minecraft:oak_stairs")).findFirst().orElseThrow();
            check(stairs.corrections() == 1 && stairs.missing() == 0, "reversed stair was counted as a replacement");
            check(job.issues().stream().anyMatch(issue -> issue.material().equals("minecraft:oak_stairs")
                    && issue.type() == dev.vitruvius.editor.plan.PlanJob.Discrepancy.WRONG_STATE), "wrong-state group omitted the stair");
        });
        doStep("place an identical fixture in an unloaded chunk", () -> {
            session.showProject(background, false);
            distantObject = AssetPlacer.place(session, FIXTURE, backgroundAt.add(new Vec3i(0, 0, 512)));
            check(distantObject != null, "failed to place the unloaded test fixture");
        });
        waitFor("composed unloaded fixture", () -> "minecraft:stone".equals(dev.vitruvius.scene.LiveScene.shared()
                .blockStateAt(backgroundAt.x(), backgroundAt.y(), backgroundAt.z() + 512)));
        doStep("keep unknown materials out of confirmed missing", () -> {
            var job = new dev.vitruvius.editor.plan.PlanJob(dev.vitruvius.editor.mc.Reconciler.core(), List.of(background));
            check(job.step(100_000_000L), "small planning job did not finish");
            var stone = job.result().stream().filter(line -> line.id().equals("minecraft:stone")).findFirst().orElseThrow();
            check(stone.total() == 2 && stone.missing() == 1 && stone.unknown() == 1
                    && stone.gathering(false) == 1 && stone.gathering(true) == 2, "unknown was not kept separate: " + stone);
            check(session.actions.undo() && session.scene().byId(distantObject) == null, "could not undo unloaded fixture");
        });
        click(Target.WORKSPACE_ASSEMBLY);
        waitFor("initial assembly preview", () -> session.workspaces.active() == Workspaces.Kind.ASSEMBLY
                && session.workbench.previewReady());
        doStep("edit the unsaved assembly graph", () -> {
            session.workbench.selfTestMoveOutput();
            assemblyNodes = session.workbench.selfTestNodes();
            assemblyCamera = session.workbench.selfTestViewState();
        });
        click(Target.WORKSPACE_LAYOUT);
        waitFor("leave edited graph", () -> session.workspaces.active() == Workspaces.Kind.LAYOUT);
        click(Target.WORKSPACE_ASSEMBLY);
        waitFor("return to edited graph", () -> session.workspaces.active() == Workspaces.Kind.ASSEMBLY
                && session.workbench.previewReady());
        doStep("unfinished assembly and preview survive switching", () -> {
            check(session.workbench.selfTestNodes() == assemblyNodes, "workspace switching lost unfinished nodes");
            check(session.workbench.selfTestViewState().equals(assemblyCamera), "workspace switching moved the assembly preview");
        });
        doStep("advanced pass", EditorUiTest::pass);
    }

    private static com.google.gson.JsonObject savedDock() {
        return com.google.gson.JsonParser.parseString(session.uiSetting(LAYOUT_DOCK, "{}")).getAsJsonObject();
    }

    private static boolean panelDocked() {
        session.workspaces.save(session);
        var state = savedDock();
        if (!state.has("panels") || !state.getAsJsonObject("panels").has("Scene")) return false;
        var panel = state.getAsJsonObject("panels").getAsJsonObject("Scene");
        float viewportWidth = ImGui.getMainViewport().getSizeX();
        return panel.get("dock").getAsInt() != 0 && panel.get("x").getAsFloat() > viewportWidth * .6f
                && panel.get("width").getAsFloat() < viewportWidth * .4f;
    }

    private static void prepareRecovery() {
        caseLabel = "persist a docked Outliner before restarting";
        waitFor("initial workspace dock tree", () -> savedDock().has("root"));
        doStep("dock Outliner to the right", () -> {
            int root = savedDock().getAsJsonObject("root").get("id").getAsInt();
            var side = new imgui.type.ImInt();
            imgui.internal.ImGui.dockBuilderSplitNode(root, imgui.flag.ImGuiDir.Right, .27f, side, new imgui.type.ImInt());
            imgui.internal.ImGui.dockBuilderDockWindow("Outliner###vitruvius-LAYOUT-default-Scene", side.get());
            imgui.internal.ImGui.dockBuilderFinish(root);
        });
        waitFor("docked Outliner saved", EditorUiTest::panelDocked);
        doStep("recovery fixture saved", EditorUiTest::pass);
    }

    private static void verifyRecovery() {
        caseLabel = "restore a docked Outliner after restart, then reset and restore it";
        waitFor("docked Outliner restored after restart", EditorUiTest::panelDocked);
        click(Target.WINDOWS);
        click(Target.RESET_LAYOUT);
        waitFor("fresh layout generation", () -> !session.workspaces.layoutKey(session).equals("workspace.LAYOUT.default"));
        click(Target.WINDOWS);
        click(Target.RESTORE_LAYOUT);
        waitFor("previous dock tree restored", () -> session.workspaces.layoutKey(session).equals("workspace.LAYOUT.default")
                && panelDocked());
        doStep("recovery pass", EditorUiTest::pass);
    }

    public static boolean testingHighway() {
        return MODE.equals("highway") && !finished;
    }

    public static void highwaySlider() {
        if (!MODE.equals("highway") || finished) return;
        if (!ImGui.isItemVisible()) ImGui.setScrollHereY(.5f);
        item(Target.WIDTH);
    }

    /** Exercise real pan and move gestures on the highway fixture and a dense graph. */
    private static void nodeCases() {
        waitFor("world ready",dev.vitruvius.editor.mc.Reconciler::active);
        var workbench = session.workbench;
        doStep("open highway", () -> {
            session.workspaces.request(Workspaces.Kind.ASSEMBLY);
        });
        doStep("load file", () -> workbench.openFile(session.schematicsDir().resolve("Roads/Highway.lasm")));
        for (String phase : List.of("PAN","DRAG","LARGE","LARGE_DRAG")) {
            int[] frame = {0};
            doStep(phase, () -> {
                if (phase.equals("LARGE")) workbench.selfTestLargeGraph();
                workbench.selfTestLayout("GRAPH");
                System.out.println("VITNODE "+phase+" nodes="+workbench.selfTestNodes());
            });
            waitFor("measure "+phase, () -> {
                if (!workbench.previewReady()) return false;
                int f=frame[0]++;
                boolean moving = workbench.selfTestCanvas(f,phase.endsWith("DRAG"));
                if (f==120) check(moving,"gesture did not engage "+phase);
                if (f==80) EditorStressTest.beginGesture();
                if (f>=80) EditorStressTest.gestureFrame();
                if (f<265) return false;
                EditorStressTest.endGesture("nodes "+phase);
                return true;
            });
        }
        doStep("node pass",EditorUiTest::pass);
    }

    /** Opt-in client test with the release highway fixture at Roads/Highway.lasm. */
    private static void highwayCases() {
        String file = "Roads/Highway.lasm";
        var controls = new java.util.HashMap<String,String>();
        var store = new dev.vitruvius.editor.core.AssemblyNode[1];
        var at = new Vec3i(13,4,-31);
        waitFor("world ready",dev.vitruvius.editor.mc.Reconciler::active);
        doStep("open asset browser", () -> {
            try {
                for (var n : dev.vitruvius.editor.io.AssemblyIo.read(session.schematicsDir().resolve(file)).graph.nodes)
                    controls.put(n.name,n.id);
            } catch (IOException e) { throw new IllegalStateException(e); }
            session.projects().newProject("Road test",Vec3i.ZERO);
            session.workspaces.request(Workspaces.Kind.ASSETS);
        });
        click(Target.ROADS);
        waitFor("nested highway tile", () -> widgets.containsKey(Target.HIGHWAY));
        doStep("drop highway", () -> {
            session.workspaces.request(Workspaces.Kind.LAYOUT);
            var id = dev.vitruvius.editor.assets.AssetBrowserWindow.dropAt(session,file,at);
            check(id!=null,"highway drop failed");
            store[0] = (dev.vitruvius.editor.core.AssemblyNode)session.scene().byId(id);
            session.setAssetControl(store[0],controls.get("Preview Length"),
                    new com.google.gson.JsonPrimitive(Integer.getInteger("vitruvius.uitest.length",256)));
            session.setAssetControl(store[0],controls.get("Zone_Mode"),new com.google.gson.JsonPrimitive(4));
            session.setAssetControl(store[0],controls.get("Cutaway_Mode"),new com.google.gson.JsonPrimitive(0));
            session.selection.set(id);
        });
        for (int mode : new int[]{0,1,2}) {
            if (mode!=0) doStep("change cutaway "+mode, () -> session.setAssetControl(store[0],
                    controls.get("Cutaway_Mode"),new com.google.gson.JsonPrimitive(mode)));
            waitFor("verify mask "+mode, () -> {
                session.showProperties=true;
                var error=session.linkProblem(store[0]);
                check(error==null,"evaluation: "+error);
                check(dev.vitruvius.heavymatica.place.PlacementStore.all().isEmpty(),"leaked persistent placement");
                var links = dev.vitruvius.heavymatica.place.PlacementStore.linked();
                for (var link : links) {
                    if (link.cutaway().ordinal()!=mode) continue;
                    for (var r : link.spec().regions()) {
                        if (!r.role().cutsTerrain()) continue;
                        var box = link.worldBoxes(r.name()).getFirst();
                        boolean cut=dev.vitruvius.heavymatica.render.cutaway.CutawayMask.cut(box.minX(),box.minY(),box.minZ());
                        if (cut!=(mode<2)) return false;
                        var parts=session.linkedParts(store[0],null);
                        for (var part : parts.parts()) if (part instanceof dev.vitruvius.editor.core.ExternalNode e
                                && e.name().equals(link.presetName())) {
                            var origin=at.add(e.transform().pos());
                            var b=link.worldBounds();
                            check(b.minX()==origin.x() && b.minY()==origin.y() && b.minZ()==origin.z(),"shifted earthworks");
                            System.out.println("VITROAD "+link.cutaway()+" cut="+cut+" bounds="+b);
                            return true;
                        }
                    }
                }
                return false;
            });
        }
        int[] frame={0}, before={0};
        long[] start={0}, revision={0};
        waitFor("warm up slider",()->{
            if (!store[0].id().equals(session.selection.active())) session.selection.set(store[0].id());
            var w=widgets.get(Target.WIDTH);
            if (w==null) return false;
            ImGui.getIO().addMousePosEvent(w.x(),w.y());
            if (!w.hovered() || ++frame[0]<100) return false;
            before[0]=session.undoStack().undoSize();
            revision[0]=dev.vitruvius.editor.mc.LasmCache.shared().revision();
            EditorStressTest.beginGesture();
            ImGui.getIO().addMouseButtonEvent(0,true);
            frame[0]=0;
            return true;
        });
        waitFor("drag lane width",()->{
            EditorStressTest.gestureFrame();
            var w=widgets.get(Target.WIDTH);
            check(w!=null,"slider disappeared");
            check(session.undoStack().undoSize()==before[0],"undo while dragging");
            check(dev.vitruvius.editor.mc.LasmCache.shared().revision()==revision[0],"evaluation while dragging");
            ImGui.getIO().addMousePosEvent(w.x()+(frame[0]>230 ? 48 : 40*(float)Math.sin(frame[0]*.1)),w.y());
            if (++frame[0]<240) return false;
            EditorStressTest.endGesture("highway slider");
            start[0]=System.nanoTime();
            ImGui.getIO().addMouseButtonEvent(0,false);
            return true;
        });
        waitFor("release and evaluate",()->{
            if (session.undoStack().undoSize()==before[0]) return false;
            check(session.undoStack().undoSize()==before[0]+1,"multiple undo entries");
            if (dev.vitruvius.editor.mc.LasmCache.shared().revision()==revision[0]) return false;
            check(session.linkedMetadata(store[0])!=null,"no result");
            check(store[0].paramOverrides().get(controls.get("Lane Width")).getAsInt()>3,"width did not change");
            System.out.println("VITROAD release-to-result ms="+(System.nanoTime()-start[0])/1e6+
                    " blocks="+session.linkedMetadata(store[0]).blockCount());
            return true;
        });
        doStep("profile result placement",()->{
            frame[0]=0;
            EditorStressTest.beginGesture();
        });
        waitFor("settle updated road",()->{
            EditorStressTest.gestureFrame();
            if (++frame[0]<180) return false;
            EditorStressTest.endGesture("highway post-release");
            check(dev.vitruvius.heavymatica.place.PlacementStore.all().isEmpty(),"leaked placements after drag");
            return true;
        });
        doStep("highway pass",EditorUiTest::pass);
    }

    private static void workspaceCases() {
        openNew();
        type("Workspace test");
        key(ImGuiKey.Enter);
        waitFor("workspace project", () -> session.scene().activeProject() != null);
        doStep("add workspace schematic", () -> {
            String name = "Workshop sample.litematic";
            var blocks = dev.vitruvius.schematic.BlockPaletteGrid.builder(3, 3, 3);
            for (int x = 0; x < 3; x++) {
                for (int z = 0; z < 3; z++) blocks.set(x, 0, z, "minecraft:stone_bricks");
                blocks.set(x, 1, 0, "minecraft:oak_planks");
            }
            try {
                dev.vitruvius.schematic.LitematicCodec.write(
                        dev.vitruvius.schematic.Schematic.singleRegion("Workshop sample", "Vitruvius", blocks.build()),
                        session.schematicsDir().resolve(name));
            } catch (IOException e) {
                throw new IllegalStateException("Could not write workspace test fixture", e);
            }
            var player = Minecraft.getInstance().player;
            var at = new dev.vitruvius.editor.core.Vec3i(player.getBlockX(), player.getBlockY(), player.getBlockZ() + 5);
            check(dev.vitruvius.editor.assets.AssetPlacer.place(session, name, at) != null, "workspace fixture was not placed");
            session.actions.run("frame");
        });
        var active = dev.vitruvius.editor.view.Workspaces.Kind.values();
        for (var workspace : active) {
            click(Target.valueOf("WORKSPACE_" + workspace.name()));
            waitFor("workspace " + workspace.name(), () -> session.workspaces.active() == workspace);
            if (Boolean.getBoolean("vitruvius.uitest.screenshots")) {
                long[] available = {0};
                waitFor("wait for rendered " + workspace.name(), () -> {
                    if (available[0] == 0) available[0] = System.nanoTime() + 800_000_000L;
                    return System.nanoTime() >= available[0];
                });
                doStep("capture " + workspace.name(), () -> {
                    var game = Minecraft.getInstance();
                    var window = game.getWindow();
                    Path directory = game.gameDirectory.toPath().resolve("screenshots");
                    Path file = directory.resolve(workspace.name().toLowerCase(java.util.Locale.ROOT) + ".png");
                    try {
                        Files.createDirectories(directory);
                        var bounds = new java.awt.Rectangle(window.getX(), window.getY(), window.getScreenWidth(), window.getScreenHeight());
                        var image = new java.awt.Robot().createScreenCapture(bounds);
                        javax.imageio.ImageIO.write(image, "png", file.toFile());
                        System.out.println("VITUI SCREENSHOT " + file.getFileName());
                    } catch (IOException | java.awt.AWTException e) {
                        throw new IllegalStateException("Could not capture workspace " + workspace.name() + ": " + e, e);
                    }
                });
            }
        }
        click(Target.WORKSPACE_LAYOUT);
        waitFor("return to Layout", () -> session.workspaces.active() == dev.vitruvius.editor.view.Workspaces.Kind.LAYOUT);
        doStep("workspace pass", EditorUiTest::pass);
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
        if (MODE.equals("highway") || MODE.equals("nodes")) Minecraft.getInstance().stop();
        System.out.println("VITUI PASS " + MODE + (MODE.equals("local") ? " " + completed + "/" + LIMIT : ""));
    }

    private static void fail(RuntimeException e) {
        finished = true;
        if (MODE.equals("highway") || MODE.equals("nodes")) Minecraft.getInstance().stop();
        System.out.println("VITUI FAIL " + MODE + " " + caseLabel + ": " + e);
    }
}
