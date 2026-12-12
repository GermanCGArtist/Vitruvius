package dev.vitruvius.editor.workbench;

import org.junit.jupiter.api.Test;
import java.util.*;
import static dev.vitruvius.editor.workbench.AssemblyGraph.*;
import static org.junit.jupiter.api.Assertions.*;

class AssemblyInterfaceTest {
    private static GraphEvaluator eval(AssemblyGraph g) {
        return new GraphEvaluator(g,path->{throw new IllegalArgumentException("Missing source "+path);});
    }

    /** An assembly "Fence" whose body makes a row of Count posts along X. */
    private static AssemblyGraph fence() {
        var g = new AssemblyGraph();
        var asm = g.add(Op.ASSEMBLY,"Fence");
        var body = asm.assembly;
        var post = body.add(Op.BLOCK,"Post");
        var count = body.add(Op.NUMBER_INPUT,"Count"); count.integer = true; count.value = 2;
        var row = body.add(Op.ARRAY,"Row").wire("geometry",post).wire("count",count);
        row.vector = new Vec3d(1,0,0);
        body.find(body.output).wire("geometry",row);
        g.output = g.add(Op.OUTPUT,"Out").wire("geometry",asm).id;
        return g;
    }
    private static Node asm(AssemblyGraph g) { return g.nodes.getFirst(); }
    private static Node port(Node owner,String name) { return AssemblyInterface.find(owner,name); }
    private static int blocks(AssemblyGraph g) { return eval(g).geometry(g.output).blocks.size(); }

    @Test void strictRangeHoldsForDefaultsAndWiredValues() {
        var g = fence();
        var count = port(asm(g),"Count");
        assertEquals(2,blocks(g));
        var ui = AssemblyInterface.edit(count);
        ui.min = 1d; ui.max = 3d; ui.strict = true;
        count.value = 9;
        assertEquals(3,blocks(g),"a strict range clamps the default");
        var ten = g.add(Op.NUMBER,"Ten"); ten.value = 10;
        asm(g).wire(count.id,ten);
        assertEquals(3,blocks(g),"and a wired value, like Houdini's locked range");
        ui.strict = false;
        assertEquals(10,blocks(g),"an open range only sets the slider");
        assertEquals(3,AssemblyInterface.limit(withStrict(),7.0));
    }
    private static Node withStrict() {
        var p = new Node(Op.NUMBER_INPUT,"p");
        var ui = AssemblyInterface.edit(p); ui.min = 0d; ui.max = 3d; ui.strict = true;
        return p;
    }

    @Test void toggleAndMenuPassWholeChoices() {
        var p = new Node(Op.NUMBER_INPUT,"Roof");
        AssemblyInterface.edit(p).widget = ParmUi.Widget.TOGGLE;
        assertEquals(1.0,AssemblyInterface.limit(p,0.3));
        assertEquals(0.0,AssemblyInterface.limit(p,0.0));
        assertTrue(AssemblyInterface.integral(p));

        var g = fence();
        var owner = asm(g);
        var mode = AssemblyInterface.add(owner,AssemblyInterface.Kind.MENU);
        assertEquals(ParmUi.Widget.MENU,mode.ui.widget);
        assertEquals(0,AssemblyInterface.menuIndex(mode));
        AssemblyInterface.choose(mode,mode.ui.menu.get(1));
        assertEquals(1.0,mode.value);
        assertEquals(1,AssemblyInterface.menuIndex(mode));

        var wood = AssemblyInterface.add(owner,AssemblyInterface.Kind.BLOCK_MENU);
        AssemblyInterface.choose(wood,wood.ui.menu.get(2));
        assertEquals("minecraft:stone_bricks",wood.block);
        assertThrows(IllegalArgumentException.class,()->AssemblyInterface.choose(mode,new ParmUi.MenuItem("bad","x")));
    }

    @Test void foldersBecomeTabsAndSections() {
        var g = fence();
        var owner = asm(g);
        var count = port(owner,"Count");
        var roof = AssemblyInterface.add(owner,AssemblyInterface.Kind.TOGGLE);
        var tilt = AssemblyInterface.add(owner,AssemblyInterface.Kind.FLOAT);
        var wood = AssemblyInterface.add(owner,AssemblyInterface.Kind.BLOCK);
        AssemblyInterface.edit(count).folder = "Shape";
        AssemblyInterface.edit(roof).folder = " Shape / Roof ";
        AssemblyInterface.edit(tilt).folder = "Shape/Roof";
        AssemblyInterface.edit(wood).folder = "Look";
        var layout = AssemblyInterface.layout(owner);
        assertTrue(layout.ports().isEmpty(),"the geometry input is a socket, not a parameter");
        assertEquals(List.of("Shape","Look"),layout.children().stream().map(AssemblyInterface.Folder::name).toList());
        var shape = layout.children().getFirst();
        assertEquals(List.of(count),shape.ports());
        assertEquals("Shape/Roof",shape.children().getFirst().path());
        assertEquals(List.of(roof,tilt),shape.children().getFirst().ports());
        assertEquals(List.of("Shape","Shape/Roof","Look"),AssemblyInterface.folders(owner));
    }

    @Test void hideAndDisableWhenReadSiblingInputs() {
        var g = fence();
        var owner = asm(g);
        var roof = AssemblyInterface.add(owner,AssemblyInterface.Kind.TOGGLE);
        roof.name = "Roof";
        var tilt = AssemblyInterface.add(owner,AssemblyInterface.Kind.FLOAT);
        AssemblyInterface.edit(tilt).hideWhen = "ch(\"Roof\") == 0";
        AssemblyInterface.edit(tilt).disableWhen = "ch(\"Count\") > 4";
        assertTrue(AssemblyInterface.hidden(owner,tilt));
        roof.value = 1;
        assertFalse(AssemblyInterface.hidden(owner,tilt));
        assertFalse(AssemblyInterface.disabled(owner,tilt));
        port(owner,"Count").value = 5;
        assertTrue(AssemblyInterface.disabled(owner,tilt));
        var offset = AssemblyInterface.add(owner,AssemblyInterface.Kind.VECTOR);
        offset.vector = new Vec3d(0,7,0);
        assertTrue(AssemblyInterface.condition(owner,"ch(\""+offset.name+".y\") == 7"));
        assertNotNull(AssemblyInterface.conditionError(owner,"ch(\"Nope\") == 1"));
        assertNull(AssemblyInterface.conditionError(owner,""));
        AssemblyInterface.edit(tilt).hideWhen = "ch(\"Nope\") == 1";
        assertFalse(AssemblyInterface.hidden(owner,tilt),"a broken condition shows the parameter");
        AssemblyInterface.edit(tilt).hidden = true;
        assertTrue(AssemblyInterface.hidden(owner,tilt));
    }

    @Test void reorderAddRemoveAndSockets() {
        var g = fence();
        var owner = asm(g);
        var geometry = owner.assembly.nodes.getFirst();
        var count = port(owner,"Count");
        assertEquals(List.of(geometry.id,count.id),owner.sockets());
        AssemblyInterface.move(owner,count,-1);
        assertEquals(List.of(count.id,geometry.id),owner.sockets(),"sockets follow the interface order");
        AssemblyInterface.move(owner,count,-1);
        assertEquals(List.of(count.id,geometry.id),owner.sockets());
        var extra = AssemblyInterface.add(owner,AssemblyInterface.Kind.INTEGER);
        assertEquals("Count 2",extra.name,"names stay unique");
        owner.presets.put("Big",new LinkedHashMap<>(Map.of(count.id,"6")));
        var six = g.add(Op.NUMBER,"Six");
        owner.wire(count.id,six);
        AssemblyInterface.remove(owner,count);
        assertFalse(owner.inputs.containsKey(count.id));
        assertTrue(owner.presets.get("Big").isEmpty());
        assertFalse(owner.assembly.nodes.contains(count));
        assertDoesNotThrow(g::validate);
    }

    @Test void settingsSurviveSaveCopyAndBadFiles() {
        var g = fence();
        var count = port(asm(g),"Count");
        var ui = AssemblyInterface.edit(count);
        ui.folder = "Shape"; ui.help = "Posts in the row"; ui.min = 5d; ui.max = 1d; ui.widget = ParmUi.Widget.SLIDER;
        ui.menu.add(new ParmUi.MenuItem(null,"1"));
        var saved = AssemblyGraph.JSON.fromJson(AssemblyGraph.JSON.toJson(g),AssemblyGraph.class);
        saved.validate();
        var loaded = port(asm(saved),"Count").ui;
        assertEquals("Shape",loaded.folder);
        assertEquals("Posts in the row",loaded.help);
        assertEquals(1d,loaded.min,"min and max swap when reversed");
        assertEquals(5d,loaded.max);
        assertEquals(ParmUi.Widget.SLIDER,loaded.widget);
        assertEquals("",loaded.menu.getFirst().label());

        var copy = g.copy();
        port(asm(copy),"Count").ui.folder = "Other";
        port(asm(copy),"Count").ui.menu.clear();
        assertEquals("Shape",ui.folder,"a copy owns its interface");
        assertEquals(1,ui.menu.size());

        var json = AssemblyGraph.JSON.toJsonTree(g).getAsJsonObject();
        var bad = json.getAsJsonArray("nodes").get(0).getAsJsonObject().getAsJsonObject("assembly")
                .getAsJsonArray("nodes");
        for (var n : bad) if (n.getAsJsonObject().get("name").getAsString().equals("Count")) {
            var u = n.getAsJsonObject().getAsJsonObject("ui");
            u.remove("folder"); u.remove("widget"); u.add("menu",null); u.remove("help");
        }
        var broken = AssemblyGraph.JSON.fromJson(json,AssemblyGraph.class);
        broken.validate();
        var fixed = port(asm(broken),"Count").ui;
        assertEquals("",fixed.folder);
        assertEquals(ParmUi.Widget.AUTO,fixed.widget);
        assertNotNull(fixed.menu);
    }

    @Test void exposingASocketKeepsItsRange() {
        var g = fence();
        var body = asm(g).assembly;
        var replace = body.add(Op.REPLACE,"Weather");
        var percent = GraphEdits.expose(body,replace,"percent");
        assertTrue(percent.ui.strict);
        assertEquals(100d,percent.ui.max);
        var transform = body.add(Op.TRANSFORM,"Turn");
        var turns = GraphEdits.expose(body,transform,"turns");
        assertEquals(ParmUi.Widget.MENU,turns.ui.widget);
        assertEquals(4,turns.ui.menu.size());
        var shape = body.add(Op.SHAPE,"Box");
        assertNull(GraphEdits.expose(body,shape,"size").ui,"vectors keep the plain field");

        // a nested assembly's input keeps its interface when exposed one level up
        var inner = body.add(Op.ASSEMBLY,"Inner");
        var tilt = AssemblyInterface.add(inner,AssemblyInterface.Kind.TOGGLE);
        var outer = GraphEdits.expose(body,inner,tilt.id);
        assertEquals(ParmUi.Widget.TOGGLE,outer.ui.widget);
        assertNotSame(tilt.ui,outer.ui);
    }

    @Test void setNodeAcceptsInterfaceSettings() {
        var g = fence();
        var count = port(asm(g),"Count");
        var patch = com.google.gson.JsonParser.parseString("{\"ui\":{\"folder\":\"A/ B\",\"min\":4,\"max\":2,\"strict\":true}}").getAsJsonObject();
        GraphOps.setParams(count,patch);
        assertEquals("A/B",count.ui.folder);
        assertEquals(2d,count.ui.min);
        assertEquals(2,blocks(g),"2 lies inside 2..4");
        count.value = 1;
        assertEquals(2,blocks(g),"1 is clamped up to the strict minimum");
    }
}
