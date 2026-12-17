package dev.vitruvius.editor;

import dev.vitruvius.editor.core.EmptyNode;
import dev.vitruvius.editor.core.FolderNode;
import dev.vitruvius.editor.core.InstanceNode;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.ObjectNode;
import dev.vitruvius.editor.core.ProjectNode;
import dev.vitruvius.editor.core.Rot;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.mc.LitematicaAdapter;
import dev.vitruvius.editor.mc.PlacementState;
import dev.vitruvius.editor.ops.AddObject;
import dev.vitruvius.editor.ops.Reparent;
import dev.vitruvius.editor.ops.SetLocks;
import dev.vitruvius.shape.VoxelResult;
import dev.vitruvius.shape.mc.ShapeSaver;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * In-game check of the editor features of Phases 1 and 2 (locks, empties, folder instances, 3D cursor, key map, views
 * and orthographic projection, pies, search, select grouped), for
 * automated runs only: off unless the game is started with {@code -Dvitruvius.editortest=1}. It creates a flat
 * creative world, writes two small test schematics, drives the editor through its own actions and commands, and checks
 * what Litematica ends up with. Prints {@code VITEDIT <step> ok} per step, then {@code VITEDIT PASS} or
 * {@code VITEDIT FAIL <step>: <why>}.
 */
public final class EditorSelfTest {
    static final boolean ON = "1".equals(System.getProperty("vitruvius.editortest"));
    private static final String WORLD = "vit-editor-test";
    private static final int STEP_TIMEOUT = 20 * 30;

    private record Step(String name, Runnable action, BooleanSupplier until) {}

    private static final List<Step> steps = new ArrayList<>();
    private static int index = -1, ticks, stepTicks, settle;
    private static boolean worldRequested, finished;

    // state shared between steps
    private static ProjectNode project;
    private static ObjectNode a, b, c;
    private static FolderNode folder;
    private static EmptyNode rig;
    private static UUID instanceId, cursorEmptyId, captureId, captureObject;
    private static Vec3i captureOrigin, dropAt;
    private static UUID droppedId;
    private static int onlineHits, planAgainAt;
    private static Path exported;
    private static dev.vitruvius.editor.assets.ThumbnailCache.Entry thumb;
    private static Vec3i base;

    private static String wbCamera;
    private static int wbNodes;

    private EditorSelfTest() {}

    /**
     * Logs {@code VITEDIT SHOT <name> <pid>} and waits (25 s at most) for {@code <game>/wbshot-<name>.done}: a script
     * outside the game captures the window meanwhile.
     */
    private static void shot(String name) {
        Path done = Minecraft.getInstance().gameDirectory.toPath().resolve("wbshot-" + name + ".done");
        long[] start = {0};
        steps.add(new Step("shot " + name, () -> {
            start[0] = System.nanoTime();
            log("SHOT " + name + " " + ProcessHandle.current().pid());
        }, () -> Files.exists(done) || System.nanoTime() - start[0] > 25_000_000_000L));
    }

    /** Whether the self-test has ended (passed or failed). */
    public static boolean finished() {
        return finished;
    }

    public static void tick(Minecraft mc) {
        if (!ON || finished) return;
        ticks++;
        try {
            if (mc.level == null) {
                if (!worldRequested && mc.gui.screen() instanceof TitleScreen && ticks > 40) {
                    worldRequested = true;
                    log("creating world " + WORLD);
                    openWorld(mc, WORLD);
                }
                if (ticks > 20 * 240) fail("world", "no world after 4 minutes");
                return;
            }
            if (index < 0) {
                if (++settle < 100) return;                  // let the world and the reconciler settle
                build();
                index = 0;
                startStep(mc);
                return;
            }
            Step s = steps.get(index);
            stepTicks++;
            if (stepTicks > 10 && s.until().getAsBoolean()) {
                log(s.name() + " ok");
                index++;
                if (index >= steps.size()) {
                    finished = true;
                    log("PASS");
                    return;
                }
                startStep(mc);
            } else if (stepTicks > STEP_TIMEOUT) {
                fail(s.name(), "condition not met after 30 s; " + describe());
            }
        } catch (Throwable t) {
            Throwable root = t;
            while (root.getCause() != null && root.getCause() != root) root = root.getCause();
            fail(index < 0 ? "setup" : steps.get(index).name(), t + (root != t ? " caused by " + root : ""));
            t.printStackTrace();
        }
    }

    private static void startStep(Minecraft mc) {
        stepTicks = 0;
        steps.get(index).action().run();
    }

    static void openWorld(Minecraft mc, String world) {
        if (mc.getLevelSource().levelExists(world)) {
            mc.createWorldOpenFlows().openWorld(world, () -> mc.gui.setScreen(new TitleScreen()));
            return;
        }
        LevelSettings settings = new LevelSettings(world, GameType.CREATIVE,
                new LevelSettings.DifficultySettings(Difficulty.PEACEFUL, false, false), true, WorldDataConfiguration.DEFAULT);
        mc.createWorldOpenFlows().createFreshLevel(world, settings, new WorldOptions(20261201L, false, false),
                WorldPresets::createTestWorldDimensions, new TitleScreen());
    }

    // ------------------------------------------------------------------ the steps

    private static EditorSession s() {
        return EditorSession.get();
    }

    private static void build() {
        Minecraft mc = Minecraft.getInstance();
        base = new Vec3i(mc.player.getBlockX() + 10, mc.player.getBlockY(), mc.player.getBlockZ() + 10);

        steps.add(new Step("editor", () -> EditorMode.enter(Minecraft.getInstance()), () -> {
            Minecraft m = Minecraft.getInstance();
            if (!EditorMode.isActive()) {                        // a screen (pause, toast) may have been up: close it and try again
                if (m.gui.screen() != null && stepTicks % 100 == 20) { log("closing " + m.gui.screen().getClass().getName()); m.gui.setScreen(null); }
                EditorMode.enter(m);
            }
            return EditorMode.isActive() && s() != null;
        }));
        if (Boolean.getBoolean("vitruvius.workbenchtest")) {
            steps.add(new Step("assembly viewport and bake", () -> {
                try {
                    var dir=Files.createTempDirectory(s().schematicsDir(),"WorkbenchTest-");
                    var fixture=new dev.vitruvius.editor.workbench.GraphEvaluator.Geometry();
                    String[] blocks={"minecraft:oak_stairs[facing=west]","minecraft:hopper[facing=east]","minecraft:glass","minecraft:chest[facing=south]"};
                    for (int i=0;i<blocks.length;i++) fixture.put(new Vec3i(i-2,1,-1),new dev.vitruvius.editor.workbench.GraphEvaluator.Cell(blocks[i],null));
                    var chest=new net.minecraft.nbt.CompoundTag();
                    chest.putString("id","minecraft:chest"); chest.putString("CustomName","Workbench fixture");
                    fixture.put(new Vec3i(1,1,-1),new dev.vitruvius.editor.workbench.GraphEvaluator.Cell(blocks[3],chest));
                    var source=dir.resolve("Fixture.litematic");
                    dev.vitruvius.editor.workbench.WorkbenchFiles.bake(fixture,source);
                    var files=new dev.vitruvius.editor.workbench.WorkbenchFiles(dir);
                    var wall=new dev.vitruvius.editor.workbench.GraphEvaluator.Geometry();
                    for (int x=-1;x<=1;x++) wall.put(new Vec3i(x,0,0),
                            new dev.vitruvius.editor.workbench.GraphEvaluator.Cell("minecraft:cobblestone_wall",null));
                    files.connectNeighbors(wall);
                    String center=wall.blocks.get(Vec3i.ZERO).state();
                    check(center.contains("east=low") && center.contains("west=low") && center.contains("up=false"),
                            "straight wall connections incorrect: "+center);
                    var imported=files.load("Fixture.litematic");
                    check(fixture.blocks.keySet().equals(imported.blocks.keySet()),"bake changed source coordinates");
                    check(imported.blocks.get(new Vec3i(-1,1,-1)).state().contains("facing=east"),"hopper lost orientation");
                    var tile=(net.minecraft.nbt.CompoundTag)imported.blocks.get(new Vec3i(1,1,-1)).blockEntity();
                    check(tile!=null && tile.getStringOr("CustomName","").equals("Workbench fixture"),"chest lost block entity data");
                    var graph=dev.vitruvius.editor.workbench.AssemblyGraph.shelf();
                    var asset=graph.add(dev.vitruvius.editor.workbench.AssemblyGraph.Op.SOURCE,"Fixture");
                    asset.path="Fixture.litematic";
                    var merge=graph.add(dev.vitruvius.editor.workbench.AssemblyGraph.Op.MERGE,"Shelf and fixture");
                    Path roleFile=dir.resolve("Clearance.heavymatic");
                    Files.writeString(roleFile,"""
                        {"version":1,"name":"Clearance","regions":[{"name":"Trench","role":"DIG","boxes":[[-2,1,-1,1,1,-1]]}]}
                        """);
                    var role=graph.add(dev.vitruvius.editor.workbench.AssemblyGraph.Op.SOURCE,"Clearance"); role.path="Clearance.heavymatic";
                    var mixed=graph.add(dev.vitruvius.editor.workbench.AssemblyGraph.Op.MERGE,"Mixed").wire("upper",role).wire("lower",asset);
                    var geometry=new dev.vitruvius.editor.workbench.GraphEvaluator(graph,files).geometry(mixed.id);
                    check(geometry.blocks.size()==4 && geometry.regions.size()==1,"DIG region altered blocks");
                    var roundTrip=dev.vitruvius.editor.workbench.WorkbenchFiles.readRegions(dev.vitruvius.editor.workbench.WorkbenchFiles.regionsJson(geometry,"Mixed"));
                    check(roundTrip.regions.equals(geometry.regions),"role export changed box or metadata");
                    var output=graph.find(graph.output);
                    merge.wire("lower",graph.find(output.inputs.get("geometry"))).wire("upper",mixed);
                    output.wire("geometry",merge);
                    var lasm=new dev.vitruvius.editor.io.AssemblyIo.Lasm("Workbench fixture");
                    dev.vitruvius.editor.workbench.GraphEdits.arrangeAll(graph);
                    lasm.graph=graph;
                    Path path=dir.resolve("Fixture.lasm");
                    dev.vitruvius.editor.io.AssemblyIo.write(lasm,path);
                    check(new dev.vitruvius.editor.mc.LasmCache().parts(path).size()==2,"missing linked placement or role volume");
                    s().workbench.openFile(path);
                } catch (java.io.IOException e) { throw new IllegalStateException(e); }
            }, ()->s().workbench.previewReady()));
            if (net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("neurath")) {
                steps.add(new Step("Neurath HUD hidden in Workbench", () -> {
                    try {
                        var layer=Class.forName("dev.neurath.client.ui.SpectateHudPillLayer");
                        check(java.util.Arrays.stream(layer.getDeclaredMethods())
                                .anyMatch(m -> m.getName().contains("hideDuringWorkbench")), "HUD mixin missing");
                        Object pill=layer.getMethod("get").invoke(null);
                        check(Boolean.FALSE.equals(layer.getMethod("visible").invoke(pill)), "spectate pill visible");
                    } catch (ReflectiveOperationException ex) { throw new IllegalStateException(ex); }
                }, () -> true));
            }
            shot("graph");
            steps.add(new Step("workbench flows top to bottom", () -> check(s().workbench.selfTestFlowsDown(), "a wire runs upwards"), () -> true));
            steps.add(new Step("workbench camera stays when the model moves", () -> {
                wbCamera = s().workbench.selfTestViewState();
                s().workbench.selfTestMoveOutput();
            }, () -> {
                if (!s().workbench.previewReady() || stepTicks < 30) return false;
                String now = s().workbench.selfTestViewState();
                check(now.equals(wbCamera), "preview camera moved from " + wbCamera + " to " + now);
                return true;
            }));
            shot("moved");
            steps.add(new Step("workbench A then H collapses every node", () -> {
                s().workbench.selfTestGraphKey(org.lwjgl.glfw.GLFW.GLFW_KEY_A, 0);
                s().workbench.selfTestGraphKey(org.lwjgl.glfw.GLFW.GLFW_KEY_H, 0);
            }, () -> s().workbench.selfTestCollapsed() == s().workbench.selfTestNodes()));
            shot("collapsed");
            steps.add(new Step("workbench Ctrl Z expands them again", () -> s().workbench.key(s(), org.lwjgl.glfw.GLFW.GLFW_KEY_Z, org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL),
                    () -> s().workbench.selfTestCollapsed() == 0));
            steps.add(new Step("workbench Shift D duplicates the selection", () -> {
                wbNodes = s().workbench.selfTestNodes();
                s().workbench.selfTestGraphKey(org.lwjgl.glfw.GLFW.GLFW_KEY_D, org.lwjgl.glfw.GLFW.GLFW_MOD_SHIFT);
                s().workbench.selfTestGraphKey(org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE, 0);
            }, () -> s().workbench.selfTestNodes() == wbNodes * 2 - 1));     // every node but the output
            steps.add(new Step("workbench Ctrl Z removes the copies", () -> s().workbench.key(s(), org.lwjgl.glfw.GLFW.GLFW_KEY_Z, org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL),
                    () -> s().workbench.selfTestNodes() == wbNodes));
            steps.add(new Step("1000 nodes and 294912 blocks", () -> s().workbench.selfTestLargeGraph(),
                    () -> s().workbench.selfTestLargeReady()));
            for (String mode : List.of("GRAPH", "MODEL", "SPLIT"))
                steps.add(new Step("large workbench " + mode, () -> s().workbench.selfTestLayout(mode),
                        () -> stepTicks >= 40 && s().workbench.selfTestLargeReady()));
            return;
        }

        steps.add(new Step("schematics", () -> {
            Path dir = s().schematicsDir().resolve("VitTest");
            write(dir, "vt_box", 4, 3, 2, "minecraft:stone");
            write(dir, "vt_cube", 2, 2, 2, "minecraft:oak_planks");
        }, () -> Files.exists(s().schematicsDir().resolve("VitTest/vt_box.litematic"))
                && Files.exists(s().schematicsDir().resolve("VitTest/vt_cube.litematic"))));

        steps.add(new Step("project", () -> {
            project = s().projectsForTest().newProject("EditorTest");
            AddObject ca = new AddObject(project.id(), -1, "A", "VitTest/vt_box.litematic", base);
            AddObject cb = new AddObject(project.id(), -1, "B", "VitTest/vt_cube.litematic", base.add(new Vec3i(10, 0, 0)));
            check(s().actions.execute(ca) && s().actions.execute(cb), "adding the objects was refused");
            a = (ObjectNode) s().scene().byId(ca.objectId());
            b = (ObjectNode) s().scene().byId(cb.objectId());
        }, () -> placedAt(a, base) && placedAt(b, base.add(new Vec3i(10, 0, 0)))));

        // ---- locks: X locked, Y free; the gizmo would grey X out; a move along X only is refused
        steps.add(new Step("locks", () -> {
            s().selection.set(a.id());
            check(s().actions.execute(new SetLocks(List.of(a.id()), Node.LOCK_X, true)), "SetLocks refused");
            check(!s().actions.move(new Vec3i(3, 0, 0)), "a move along a locked axis was not refused");
            check(s().actions.move(new Vec3i(3, 2, 0)), "a move along X and Y was refused");
            check(dev.vitruvius.editor.ops.Locks.commonWorldMoveMask(s().scene(), List.of(a.id())) == Node.LOCK_X, "gizmo lock mask is not X");
        }, () -> placedAt(a, base.add(new Vec3i(0, 2, 0)))));

        steps.add(new Step("pick lock", () -> {
            check(s().actions.execute(new SetLocks(List.of(b.id()), Node.LOCK_SELECT, true)), "SetLocks(select) refused");
            boolean listed = false;
            for (var cand : s().boxes().candidates()) if (cand.id().equals(b.id())) listed = true;
            check(!listed, "a pick-locked object is still a picking candidate");
        }, () -> true));

        // ---- empties: B goes into an empty; moving the empty carries it although B is locked against picking
        steps.add(new Step("empty", () -> {
            s().selection.set(project.id());
            check(s().actions.run("add.empty"), "add.empty failed");
            rig = (EmptyNode) s().scene().byId(s().selection.active());
            check(s().actions.execute(new Reparent(List.of(b.id()), rig.id(), -1)), "parenting B to the empty was refused");
            s().selection.set(rig.id());
            check(s().actions.move(new Vec3i(0, 5, 0)), "moving the empty was refused");
        }, () -> placedAt(b, base.add(new Vec3i(10, 5, 0)))));

        steps.add(new Step("empty turn", () -> {
            Vec3i pivot = s().scene().worldTransform(rig).pos();
            check(s().actions.execute(new dev.vitruvius.editor.ops.Rotate(List.of(rig.id()), pivot, 1)), "turning the empty was refused");
        }, () -> {
            PlacementState st = stateOf(b);
            return st != null && st.rot() == Rot.CW_90;
        }));

        // ---- folder instance: C in a folder, instanced 20 blocks away; a change to the folder shows in the instance
        steps.add(new Step("instance", () -> {
            var nf = new dev.vitruvius.editor.ops.NewFolder(project.id(), "Kit", -1);
            check(s().actions.execute(nf), "new folder refused");
            folder = (FolderNode) s().scene().byId(nf.folderId());
            AddObject cc = new AddObject(folder.id(), -1, "C", "VitTest/vt_cube.litematic", base.add(new Vec3i(0, 0, 10)));
            check(s().actions.execute(cc), "adding C refused");
            c = (ObjectNode) s().scene().byId(cc.objectId());
            instanceId = s().actions.addInstance(folder, base.add(new Vec3i(20, 0, 10)));
            check(instanceId != null, "addInstance refused");
        }, () -> countAt(fileOf(c), base.add(new Vec3i(0, 0, 10))) == 1 && countAt(fileOf(c), base.add(new Vec3i(20, 0, 10))) == 1));

        steps.add(new Step("instance follows", () -> {
            s().selection.set(c.id());
            check(s().actions.move(new Vec3i(0, 3, 0)), "moving C refused");
        }, () -> countAt(fileOf(c), base.add(new Vec3i(0, 3, 10))) == 1 && countAt(fileOf(c), base.add(new Vec3i(20, 3, 10))) == 1));

        steps.add(new Step("make real", () -> {
            s().selection.set(instanceId);
            check(s().actions.run("instance.realise"), "make real failed");
        }, () -> s().scene().byId(instanceId) == null && s().selection.active() != null
                && s().scene().byId(s().selection.active()) instanceof EmptyNode e && e.children().size() == 1
                && placedAt((ObjectNode) e.children().get(0), base.add(new Vec3i(20, 3, 10)))));

        // ---- 3D cursor: a new empty lands on it
        steps.add(new Step("cursor", () -> {
            s().cursor3d = base.add(new Vec3i(-7, 4, -7));
            s().selection.set(project.id());
            check(s().actions.run("add.empty"), "add.empty at the cursor failed");
            cursorEmptyId = s().selection.active();
        }, () -> s().scene().byId(cursorEmptyId) instanceof EmptyNode e && s().scene().worldTransform(e).pos().equals(base.add(new Vec3i(-7, 4, -7)))));

        // ---- keys: the editor shortcuts are in Liskov's registry, and Ctrl+Z undoes through the key map
        steps.add(new Step("keymap", () -> {
            var reg = dev.liskov.ui.shortcut.ShortcutRegistry.get();
            EditorKeys.lookup();
            boolean found = false;
            for (var spec : reg.specs()) if (spec.id().equals(EditorKeys.PREFIX + "parent.set")) found = true;
            check(found, "editor shortcuts are not in Liskov's registry");
            check(s().onKey(GLFW.GLFW_KEY_Z, GLFW.GLFW_MOD_CONTROL), "Ctrl+Z was not handled");
        }, () -> s().scene().byId(cursorEmptyId) == null));

        // ---- Phase 2: views, auto orthographic, the game's projection, picking in ortho, pie, search, grouped
        steps.add(new Step("top view", () -> {
            s().selection.set(a.id());
            s().actions.run("frame");
            check(s().runShortcut("view.top"), "view.top not handled");
        }, () -> {
            var cam = dev.vitruvius.editor.cam.EditorCamera.get();
            return cam.ortho() && Math.abs(cam.pitch() - 89.9f) < 0.5f && orthoMatrix();
        }));

        steps.add(new Step("pick in ortho", () -> { }, () -> {
            Minecraft gm = Minecraft.getInstance();
            var r = dev.vitruvius.editor.mc.Picking.pickAt(s(), gm, gm.getWindow().getScreenWidth() / 2.0, gm.getWindow().getScreenHeight() / 2.0);
            return a.id().equals(r.owner());
        }));

        steps.add(new Step("orbit leaves auto ortho", () -> s().runShortcut("view.orbit.left"),
                () -> !dev.vitruvius.editor.cam.EditorCamera.get().ortho() && !orthoMatrix()));

        steps.add(new Step("ortho toggle", () -> {
            s().runShortcut("view.ortho");
            s().runShortcut("view.orbit.right");                 // a chosen ortho view stays ortho when orbiting
        }, () -> dev.vitruvius.editor.cam.EditorCamera.get().ortho() && orthoMatrix()));

        steps.add(new Step("perspective again", () -> s().runShortcut("view.ortho"),
                () -> !dev.vitruvius.editor.cam.EditorCamera.get().ortho() && !orthoMatrix()));

        steps.add(new Step("pie", () -> {
            check(s().runShortcut("view.pie"), "view.pie not handled");
            check(dev.vitruvius.editor.view.PieMenu.isOpen(), "the view pie did not open");
            dev.vitruvius.editor.view.PieMenu.close();
            check(s().runShortcut("snap.menu"), "snap pie not handled");
            check(dev.vitruvius.editor.view.PieMenu.isOpen(), "the snap pie did not open");
            dev.vitruvius.editor.view.PieMenu.close();
        }, () -> true));

        steps.add(new Step("search", () -> {
            var all = dev.vitruvius.editor.view.SearchWindow.collect(s());
            var hits = dev.vitruvius.editor.ui.CommandSearch.rank("fr ev", all, 3);
            check(!hits.isEmpty() && hits.get(0).label().equals("Frame everything"), "search for 'fr ev' gave " + hits);
            boolean menuEntry = false;
            for (var e : all) if (e.label().startsWith("Lock move")) menuEntry = true;
            check(menuEntry, "the selection's menu entries are not searchable");
            s().runShortcut("search");
        }, () -> s().searchOpen));

        steps.add(new Step("select grouped", () -> {
            s().searchOpen = false;
            s().selection.set(a.id());
            check(s().actions.run("select.same.kind"), "select.same.kind failed");
        }, () -> s().selection.ids().contains(b.id()) && s().selection.ids().contains(c.id())));

        // ---- Phase 3: Litematica's render layers
        steps.add(new Step("layer pie", () -> {
            check(s().runShortcut("layer.pie"), "layer.pie not handled");
            check(dev.vitruvius.editor.view.PieMenu.isOpen(), "the layer pie did not open");
            dev.vitruvius.editor.view.PieMenu.close();
        }, () -> true));

        steps.add(new Step("single layer", () -> {
            var v = s().layers().withAxis(1).withMode(dev.vitruvius.editor.ui.LayerView.Mode.SINGLE).at(base.y() + 2);
            s().setLayers(v);
        }, () -> {
            var v = dev.vitruvius.editor.mc.LayerAdapter.read();
            return v.mode() == dev.vitruvius.editor.ui.LayerView.Mode.SINGLE && v.single() == base.y() + 2
                    && dev.vitruvius.editor.mc.LayerAdapter.shows(base.x(), base.y() + 2, base.z())
                    && !dev.vitruvius.editor.mc.LayerAdapter.shows(base.x(), base.y(), base.z());
        }));

        steps.add(new Step("layer step", () -> s().runShortcut("layer.up"),
                () -> dev.vitruvius.editor.mc.LayerAdapter.read().single() == base.y() + 3));

        steps.add(new Step("layer range of selection", () -> {
            s().selection.set(a.id());
            check(s().runShortcut("layer.selection"), "layer.selection failed");
        }, () -> {
            var v = dev.vitruvius.editor.mc.LayerAdapter.read();
            var box = s().boxes().unionOf(s().scene(), List.of(a.id()));
            return v.mode() == dev.vitruvius.editor.ui.LayerView.Mode.RANGE && v.min() == box.min().y() && v.max() == box.maxExclusive().y() - 1;
        }));

        steps.add(new Step("all layers", () -> s().runShortcut("layer.all"),
                () -> dev.vitruvius.editor.mc.LayerAdapter.read().mode() == dev.vitruvius.editor.ui.LayerView.Mode.ALL));

        // ---- Phase 4: capture objects (blocks of the flat test world under the player)
        steps.add(new Step("capture add", () -> {
            Minecraft gm = Minecraft.getInstance();
            int gy = gm.player.getBlockY() - 4;                          // the ground layers of the flat world
            captureOrigin = new Vec3i(gm.player.getBlockX() + 30, gy, gm.player.getBlockZ());
            var data = dev.vitruvius.editor.capture.CaptureData.withBoxes(dev.vitruvius.editor.capture.CaptureData.create(),
                    List.of(new dev.vitruvius.editor.core.Box(Vec3i.ZERO, new Vec3i(3, 4, 3))));
            data.addProperty(dev.vitruvius.editor.capture.CaptureData.NAME, "vt_capture");
            var add = new dev.vitruvius.editor.ops.AddExternal(project.id(), -1, dev.vitruvius.editor.capture.CaptureType.ID, "Ground", data, captureOrigin);
            check(s().actions.execute(add), "adding a capture was refused");
            captureId = add.nodeId();
        }, () -> s().scene().byId(captureId) instanceof dev.vitruvius.editor.core.ExternalNode));

        steps.add(new Step("capture save and replace", () -> {
            var n = (dev.vitruvius.editor.core.ExternalNode) s().scene().byId(captureId);
            dev.vitruvius.editor.capture.CaptureSaver.saveAndReport(s(), n, true);
            captureObject = s().selection.active();
        }, () -> {
            Path f = s().schematicsDir().resolve("Captures/vt_capture.litematic");
            if (!Files.exists(f) || captureObject == null || !(s().scene().byId(captureObject) instanceof ObjectNode o)) return false;
            var la = LitematicaAdapter.shared();
            var h = la.loadPrivate(f);
            if (h == null || !new Vec3i(3, 4, 3).equals(la.size(h))) return false;
            long blocks = 0;
            for (var e : LitematicaAdapter.blockCounts(h).entrySet()) if (!e.getKey().contains("air")) blocks += e.getValue();
            return blocks >= 9 && s().scene().byId(captureId).hidden() && placedAt(o, captureOrigin);
        }));

        steps.add(new Step("capture to Litematica selection", () -> {
            var n = (dev.vitruvius.editor.core.ExternalNode) s().scene().byId(captureId);
            dev.vitruvius.editor.capture.CaptureSaver.pushToSelection(s(), n);
        }, () -> {
            var sel = fi.dy.masa.litematica.data.DataManager.getSelectionManager().getCurrentSelection();
            if (sel == null || sel.getAllSubRegionBoxes().size() != 1) return false;
            var b = sel.getAllSubRegionBoxes().get(0);
            return b.getPos1() != null && Math.min(b.getPos1().getY(), b.getPos2().getY()) == captureOrigin.y();
        }));

        // ---- Phase 5: asset browser (thumbnail made, cached and uploaded; a drop places the file)
        steps.add(new Step("asset thumbnail", () -> {
            s().showAssets = true;
            thumb = dev.vitruvius.editor.assets.AssetBrowserWindow.cache(s()).get(s().schematicsDir().resolve("VitTest/vt_box.litematic"));
            check(thumb != null, "no thumbnail entry");
        }, () -> {
            if (thumb.failed()) throw new IllegalStateException("the thumbnail could not be made");
            if (!thumb.ready()) return false;
            var info = thumb.info();
            long tex = dev.vitruvius.editor.assets.AssetBrowserWindow.cache(s()).texture(thumb);
            boolean cached = false;
            try (var st = Files.list(s().schematicsDir().resolve(".vitruvius-thumbs"))) {
                cached = st.anyMatch(f -> f.getFileName().toString().endsWith(".vthumb"));
            } catch (Exception ignored) {
                // not yet
            }
            return tex != 0 && cached && info.sizeX() == 4 && info.sizeY() == 3 && info.sizeZ() == 2 && info.blocks() == 24;
        }));

        steps.add(new Step("asset drop", () -> {
            dropAt = base.add(new Vec3i(0, 0, -15));
            droppedId = dev.vitruvius.editor.assets.AssetBrowserWindow.dropAt(s(), "VitTest/vt_cube.litematic", dropAt);
            check(droppedId != null, "the drop was refused");
        }, () -> s().scene().byId(droppedId) instanceof ObjectNode o && placedAt(o, dropAt)));

        // ---- Phase 5: the Online tab (needs the network: without it the step logs why and goes on)
        steps.add(new Step("online search", () -> dev.vitruvius.editor.assets.OnlineTab.search("farm", dev.vitruvius.editor.assets.online.MinemevApi.Sort.POPULAR, 1), () -> {
            var page = dev.vitruvius.editor.assets.OnlineTab.shown();
            String err = dev.vitruvius.editor.assets.OnlineTab.error();
            if (err != null) {
                log("online skipped: " + err);
                return true;
            }
            if (page == null || page.results().isEmpty()) return false;
            onlineHits = page.results().size();
            return true;
        }));

        steps.add(new Step("online thumbnail", () -> { }, () -> {
            var page = dev.vitruvius.editor.assets.OnlineTab.shown();
            if (page == null) return true;                                   // skipped above
            var c = dev.vitruvius.editor.assets.AssetBrowserWindow.cache(s());
            for (var r : page.results()) {
                if (!r.thumbUrl().endsWith(".png") && !r.thumbUrl().endsWith(".jpg")) continue;
                var e = dev.vitruvius.editor.assets.OnlineTab.thumbnailForTest(c, r);
                if (e == null) continue;
                if (e.failed()) throw new IllegalStateException("the picture " + r.thumbUrl() + " could not be read");
                return e.ready() && c.texture(e) != 0;
            }
            return true;                                                      // no PNG or JPEG on the page
        }));

        // ---- Phase 6: planning (counts against Litematica's own list, then only what is not built yet, then Excel)
        steps.add(new Step("plan count", () -> dev.vitruvius.editor.plan.PlanningWindow.open(s(), List.of(a)), () -> {
            var job = dev.vitruvius.editor.plan.PlanningWindow.job();
            if (job == null) return false;
            job.step(50_000_000L);
            if (!job.finished()) return false;
            var stone = line(job, "minecraft:stone");
            var la = LitematicaAdapter.shared();
            var h = la.loadPrivate(s().schematicsDir().resolve("VitTest/vt_box.litematic"));
            long litematica = 0;
            for (var e : fi.dy.masa.litematica.materials.MaterialListUtils.createMaterialListFor(h.schematic())) {
                if (net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(e.getStack().getItem()).toString().equals("minecraft:stone")) litematica = e.getCountTotal();
            }
            if (stone == null || stone.total() != 24 || litematica != 24) throw new IllegalStateException("stone: ours " + (stone == null ? "none" : stone.total()) + ", Litematica " + litematica);
            return stone.missing() == 24;
        }));

        steps.add(new Step("plan not yet built", () -> {
            var origin = LitematicaAdapter.shared().read(a.placementIds().get(ObjectNode.BASE_CELL)).origin();
            var server = Minecraft.getInstance().getSingleplayerServer();
            server.execute(() -> {
                for (int i = 0; i < 4; i++) {
                    server.overworld().setBlock(new net.minecraft.core.BlockPos(origin.x() + i, origin.y(), origin.z()),
                            net.minecraft.world.level.block.Blocks.STONE.defaultBlockState(), 3);
                }
            });
            planAgainAt = stepTicks + 40;
        }, () -> {
            if (stepTicks < planAgainAt) return false;
            if (stepTicks == planAgainAt) dev.vitruvius.editor.plan.PlanningWindow.open(s(), List.of(a));
            var job = dev.vitruvius.editor.plan.PlanningWindow.job();
            job.step(50_000_000L);
            if (!job.finished()) return false;
            var stone = line(job, "minecraft:stone");
            return stone != null && stone.total() == 24 && stone.missing() == 20;
        }));

        steps.add(new Step("plan export", () -> {
            var job = dev.vitruvius.editor.plan.PlanningWindow.job();
            exported = dev.vitruvius.editor.plan.PlanningWindow.export(s(), job.result());
            check(exported != null, "the export failed");
            log("exported " + exported.toAbsolutePath());
        }, () -> exported != null && Files.exists(exported)));

        // ---- Phase 7: outliner tabs, views and tags, drawn for a moment
        steps.add(new Step("outliner views", () -> {
            s().showScene = true;
            s().tree.setScope(project.id());
            s().tree.setView(dev.vitruvius.editor.ui.TreeModel.View.VISIBLE);
            s().tree.setSearch("t:empty t:instance");
            s().actions.execute(new SetLocks(List.of(rig.id()), Node.LOCK_TRANSFORM, true));
        }, () -> {
            if (stepTicks < 40) return false;                          // let the Scene window draw it
            var rows = s().tree.rows(s().scene(), java.util.Set.of(), java.util.Set.of());
            boolean onlyProject = rows.stream().allMatch(r -> s().scene().projectOf(r.node()) == project);
            boolean onlyTypes = rows.stream().filter(r -> !r.ancestorOnly()).allMatch(r -> r.node() instanceof EmptyNode
                    || r.node() instanceof dev.vitruvius.editor.core.InstanceNode);
            s().tree.setScope(null);
            s().tree.setView(dev.vitruvius.editor.ui.TreeModel.View.ALL);
            s().tree.setSearch("");
            return !rows.isEmpty() && onlyProject && onlyTypes;
        }));

        // ---- the project file keeps it all
        steps.add(new Step("save", () -> s().projectsForTest().saveAll(), () -> {
            try {
                Path f = s().projectsForTest().projectDir(project).resolve("project.vproj");
                if (!Files.exists(f)) return false;
                String text = Files.readString(f);
                return text.contains("\"type\": \"empty\"") && text.contains("\"locks\": 1") && text.contains("\"locks\": 16");
            } catch (Exception e) {
                return false;
            }
        }));
    }

    // ------------------------------------------------------------------ helpers

    /** Whether the game's camera draws orthographically now (the bottom row of the projection is 0 0 0 1). */
    private static boolean orthoMatrix() {
        var m = Minecraft.getInstance().gameRenderer.mainCamera().getViewRotationProjectionMatrix(new org.joml.Matrix4f());
        return Math.abs(m.m33() - 1f) < 1e-4f && Math.abs(m.m23()) < 1e-4f;
    }

    private static dev.vitruvius.editor.plan.PlanJob.Line line(dev.vitruvius.editor.plan.PlanJob job, String id) {
        for (var l : job.result()) if (l.id().equals(id)) return l;
        return null;
    }

    private static void write(Path dir, String name, int sx, int sy, int sz, String block) {
        short[] cells = new short[sx * sy * sz];
        java.util.Arrays.fill(cells, (short) 1);
        String err = ShapeSaver.write(new VoxelResult(sx, sy, sz, cells, List.of(block), cells.length), dir, name);
        check(err == null || err.equals("File exists"), "writing " + name + ": " + err);
    }

    private static String fileOf(ObjectNode o) {
        return o.file().substring(o.file().lastIndexOf('/') + 1);
    }

    private static PlacementState stateOf(ObjectNode o) {
        String id = o.placementIds().get(ObjectNode.BASE_CELL);
        return id == null ? null : LitematicaAdapter.shared().read(id);
    }

    private static boolean placedAt(ObjectNode o, Vec3i origin) {
        PlacementState st = stateOf(o);
        return st != null && st.origin().equals(origin);
    }

    /** How many Litematica placements of a file name sit at a block. */
    private static int countAt(String fileName, Vec3i origin) {
        int n = 0;
        LitematicaAdapter la = LitematicaAdapter.shared();
        for (String id : la.allHashIds()) {
            PlacementState st = la.read(id);
            if (st != null && st.file() != null && st.file().getFileName().toString().equals(fileName) && st.origin().equals(origin)) n++;
        }
        return n;
    }

    private static String describe() {
        StringBuilder sb = new StringBuilder("placements:");
        LitematicaAdapter la = LitematicaAdapter.shared();
        for (String id : la.allHashIds()) {
            PlacementState st = la.read(id);
            if (st != null) sb.append(' ').append(st.file() == null ? "?" : st.file().getFileName()).append('@').append(st.origin().x()).append(',')
                    .append(st.origin().y()).append(',').append(st.origin().z()).append('/').append(st.rot());
        }
        return sb.toString();
    }

    private static void check(boolean ok, String why) {
        if (!ok) throw new IllegalStateException(why);
    }

    private static void fail(String step, String why) {
        finished = true;
        log("FAIL " + step + ": " + why);
    }

    private static void log(String msg) {
        System.out.println("VITEDIT " + msg);
    }
}
