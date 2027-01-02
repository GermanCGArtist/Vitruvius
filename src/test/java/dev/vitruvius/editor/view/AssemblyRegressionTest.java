package dev.vitruvius.editor.view;

import com.google.gson.JsonPrimitive;
import dev.vitruvius.editor.assets.AssetPlacer;
import dev.vitruvius.editor.core.*;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.editor.mc.LinkPaths;
import dev.vitruvius.editor.ops.*;
import dev.vitruvius.editor.workbench.AssemblyGraph;
import dev.vitruvius.editor.workbench.AssemblyGraph.Op;
import dev.vitruvius.editor.workbench.SceneOutput;
import dev.vitruvius.editor.workbench.Vec3d;
import dev.vitruvius.heavymatica.core.Box3i;
import dev.vitruvius.heavymatica.core.HeavymaticJson;
import dev.vitruvius.heavymatica.core.RegionRole;
import dev.vitruvius.heavymatica.place.CutawayMode;
import dev.vitruvius.heavymatica.place.PlacementStore;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class AssemblyRegressionTest {
    @BeforeAll static void boot() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @TempDir Path root;

    @Test void earthworksFollowGeometryExactlyOnce() throws Exception {
        var definition = new AssemblyIo.Lasm("Road");
        var graph = definition.graph = new AssemblyGraph();
        var stone = graph.add(Op.BLOCK,"Stone");
        stone.block = "minecraft:stone";
        var move = graph.add(Op.TRANSFORM,"Offset").wire("geometry",stone);
        move.vector = new Vec3d(-17,5,39);
        var role = graph.add(Op.ASSIGN_ROLE,"Protect").wire("geometry",move);
        role.role = RegionRole.DIG;
        var both = graph.add(Op.MERGE,"Merge").wire("lower",move).wire("upper",role);
        graph.output = graph.add(Op.OUTPUT,"Output").wire("geometry",both).id;
        var result = SceneOutput.evaluate(root.resolve("road.lasm"),root,definition,
                Map.of("Cutaway_Mode",new JsonPrimitive(1)));
        var earth = (ExternalNode)result.parts().getFirst();
        var geometry = (ObjectNode)result.parts().getLast();
        assertEquals(new Vec3i(-17,5,39),geometry.transform().pos());
        assertEquals(geometry.transform(),earth.transform());
        assertEquals(new Box3i(0,0,0,0,0,0),HeavymaticJson.read(earth.data().get("spec").getAsString()).bounds());
        var parent = Transform.IDENTITY.withPos(new Vec3i(100,50,-100));
        var promoted = SceneOutput.promoteEarthworks(earth,parent.then(earth.transform()));
        try {
            assertEquals(new Box3i(83,55,-61,83,55,-61),promoted.worldBounds());
            assertEquals(CutawayMode.CUTAWAY_ONLY,promoted.cutaway());
        } finally { PlacementStore.remove(promoted); }

        var file = root.resolve("road.lasm");
        AssemblyIo.write(definition,file);
        project.setPath(root.toString());
        project.setWorld("world");
        project.setDim("overworld");
        scene.openProject(project);
        var road = new AssemblyNode("Road");
        road.setTransform(parent);
        road.setSource(new AssemblyNode.Link("road.lasm"));
        road.setParamOverrides(Map.of("Cutaway_Mode",new JsonPrimitive(0)));
        project.addChild(road);
        var cache = dev.vitruvius.editor.mc.LasmCache.shared();
        var core = new dev.vitruvius.editor.mc.ReconcileCore(
                new dev.vitruvius.editor.mc.VitruviusPlacementPort(new dev.vitruvius.scene.LiveScene()),
                p -> new Vec3i(1,1,1),cache,root);
        try {
            long until = System.nanoTime()+5_000_000_000L;
            while (cache.parts(file,root,road)==null && System.nanoTime()<until) Thread.sleep(5);
            core.reconcile(scene,"world","overworld",1);
            var live = PlacementStore.linked().getFirst();
            assertTrue(live.cutaway().cutsTerrain());
            assertEquals(promoted.worldBounds(),live.worldBounds());
            assertTrue(PlacementStore.renderables().contains(live));
            assertFalse(PlacementStore.all().contains(live));
            road.setHidden(true);
            core.reconcile(scene,"world","overworld",2);
            assertTrue(PlacementStore.linked().isEmpty());
        } finally {
            PlacementStore.setLinked(java.util.List.of());
            cache.invalidate(file);
        }
    }

    private final Scene scene = new Scene();
    private final ProjectNode project = new ProjectNode("P");
    private UndoStack stack() {
        project.setPath("Projects/P");
        scene.openProject(project);
        return new UndoStack(new EditContext(scene,new NioFileSystemPort(root),null));
    }

    @Test void nestedLocalAssemblyUsesRelativeLink() throws Exception {
        var stack = stack();
        var file = root.resolve("Transport/Roads/Bridge.lasm");
        Files.createDirectories(file.getParent());
        AssemblyIo.write(new AssemblyIo.Lasm("Bridge"),file);
        assertTrue(AssetPlacer.placeable("transport/roads/bridge.lasm"));
        var base = root.resolve(project.path());
        var pose = Transform.IDENTITY.withPos(new Vec3i(31,2,7));
        var link = AssetPlacer.link(project.id(),"Bridge",base,file,pose);
        assertTrue(stack.execute(link).isEmpty());
        var node = (AssemblyNode)scene.byId(link.assemblyId());
        var path = ((AssemblyNode.Link)node.source()).path();
        assertFalse(Path.of(path).isAbsolute());
        assertEquals(file,LinkPaths.target(base,path));
        assertEquals(pose,node.transform());
    }

    @Test void asyncEditsReplaceOneCacheFile() throws Exception {
        var cache = dev.vitruvius.editor.mc.LasmCache.shared();
        var file = root.resolve("beam.lasm");
        var definition = new AssemblyIo.Lasm("Beam");
        var graph = definition.graph = new AssemblyGraph();
        var block = graph.add(Op.BLOCK,"Stone");
        block.block = "minecraft:stone";
        var offset = graph.add(Op.VECTOR_INPUT,"Offset");
        var move = graph.add(Op.TRANSFORM,"Move").wire("geometry",block).wire("offset",offset);
        graph.output = graph.add(Op.OUTPUT,"Output").wire("geometry",move).id;
        AssemblyIo.write(definition,file);
        var node = new AssemblyNode("Beam");
        String path = null;
        try {
            for (int x : new int[]{5,8,13}) {
                node.setParamOverrides(Map.of(offset.id,AssemblyGraph.JSON.toJsonTree(new int[]{x,0,0})));
                long before = cache.revision();
                cache.parts(file,root,node);
                long until = System.nanoTime()+5_000_000_000L;
                while (before == cache.revision() && System.nanoTime()<until) Thread.sleep(5);
                var parts = cache.parts(file,root,node);
                assertNotNull(parts,cache.problem(file,node));
                var part = (ObjectNode)parts.getFirst();
                assertEquals(x,part.transform().pos().x());
                assertEquals(new Vec3i(1,1,1),part.embeddedSize(),
                        "In-memory preview part must expose embedded bounds for picking");
                assertTrue(part.extra().has("inMemory") && part.extra().get("inMemory").getAsBoolean(),
                        "Live LasmCache preview must stay in memory");
                assertNotNull(cache.schematic(file,node,""), "In-memory schematic must be present for latest revision");
                if (path!=null) assertEquals(path,part.file());
                path=part.file();
            }
            assertFalse(Files.exists(root.resolve(".cache/assemblies")),
                    "Live LasmCache interactive preview must not write stale files to .cache/assemblies");
        } finally { cache.invalidate(file); }
    }

    @Test void sliderCommitsOnlyOnRelease() {
        var stack = stack();
        var node = new AssemblyNode("Road");
        var link = new AssemblyNode.Link("road.lasm");
        node.setSource(link);
        project.addChild(node);
        var drag = new ParameterDrag();
        for (int i=1;i<=100;i++) {
            assertNull(drag.update("width",i,new JsonPrimitive(i),true,false));
            assertEquals(i,drag.preview("width",i,null).getAsInt());
        }
        assertEquals(0,stack.undoSize());
        var value = drag.update("width",101,null,false,true);
        assertEquals(100,value.getAsInt());
        assertTrue(stack.execute(new EditAssemblyAsset(node,link,Map.of("width",value))).isEmpty());
        assertNull(drag.update("width",102,null,false,true));
        assertEquals(1,stack.undoSize());
        assertTrue(stack.undo());
        assertTrue(node.paramOverrides().isEmpty());
    }
}
