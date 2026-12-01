package dev.vitruvius.editor.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.vitruvius.editor.core.ArrayModifier;
import dev.vitruvius.editor.core.EmptyNode;
import dev.vitruvius.editor.core.FolderNode;
import dev.vitruvius.editor.core.InstanceNode;
import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.ObjectNode;
import dev.vitruvius.editor.core.ProjectNode;
import dev.vitruvius.editor.core.Scene;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TreeViewsTest {
    private final Scene scene = new Scene();
    private final ProjectNode castle = new ProjectNode("Castle"), farm = new ProjectNode("Iron farm");
    private final FolderNode walls = new FolderNode("walls");
    private final ObjectNode gate = new ObjectNode("gate", "files/gate.litematic"), tower = new ObjectNode("tower", "files/t.litematic");
    private final ObjectNode pen = new ObjectNode("pen", "files/pen.litematic");
    private final EmptyNode rig = new EmptyNode("rig");
    private final InstanceNode copy = new InstanceNode("walls instance", walls.id());
    private final TreeModel tree = new TreeModel();

    TreeViewsTest() {
        castle.addChild(walls);
        walls.addChild(gate);
        castle.addChild(rig);
        rig.addChild(tower);
        castle.addChild(copy);
        farm.addChild(pen);
        scene.openProject(castle);
        scene.openProject(farm);
        ArrayModifier a = new ArrayModifier();
        a.enabled = true;
        tower.setMods(List.of(a));
    }

    private List<String> names() {
        return names(Set.of());
    }

    private List<String> names(Set<UUID> selected) {
        return tree.rows(scene, Set.of(), selected).stream().map(r -> r.node().name()).toList();
    }

    @Test
    void aProjectTabShowsOnlyThatProject() {
        tree.setScope(farm.id());
        assertEquals(List.of("Iron farm", "pen"), names());
        tree.setScope(null);
        assertTrue(names().containsAll(List.of("Castle", "Iron farm", "Loose")));
    }

    @Test
    void aClosedProjectsTabFallsBackToAll() {
        tree.setScope(farm.id());
        scene.closeProject(farm);
        assertTrue(names().contains("Castle"));
        assertEquals(null, tree.scope());
    }

    @Test
    void activeProjectOnly() {
        tree.setView(TreeModel.View.ACTIVE);
        List<String> n = names();
        assertTrue(n.contains("Castle"));
        assertFalse(n.contains("Iron farm"));
        assertFalse(n.contains("Loose"));
    }

    @Test
    void typeTagsFindInstancesEmptiesAndArrays() {
        tree.setSearch("t:instance");
        assertEquals(List.of("Castle", "walls instance"), names());
        tree.setSearch("t:empty");
        assertEquals(List.of("Castle", "rig"), names());
        tree.setSearch("t:array");
        assertEquals(List.of("Castle", "rig", "tower"), names(), "the empty shows only as the way to its child");
        tree.setSearch("t:empty t:instance");
        assertEquals(List.of("Castle", "rig", "walls instance"), names(), "several tags: any of them");
        tree.setSearch("t:folder");
        assertEquals(List.of("Castle", "walls"), names());
    }

    @Test
    void aProjectTagAndNameTextCombine() {
        tree.setSearch("p:iron");
        assertEquals(List.of("Iron farm", "pen"), names());
        tree.setSearch("p:castle ga");
        assertEquals(List.of("Castle", "walls", "gate"), names());
        TreeModel.Row gateRow = tree.rows(scene, Set.of()).get(2);
        assertEquals(0, gateRow.matchStart());
        assertEquals(2, gateRow.matchLen(), "the highlight covers the name text, not the tags");
    }

    @Test
    void selectedOnlyAndVisibleOnly() {
        tree.setView(TreeModel.View.SELECTED);
        assertEquals(List.of("Castle", "rig", "tower"), names(Set.of(tower.id())));
        tree.setView(TreeModel.View.VISIBLE);
        walls.setHidden(true);
        List<String> n = names();
        assertFalse(n.contains("gate"), "hidden through its folder");
        assertTrue(n.contains("pen"));
    }

    @Test
    void collapseAndExpandAll() {
        tree.setAllOpen(scene, true);
        assertTrue(tree.isOpen(walls) && tree.isOpen(rig));
        tree.setAllOpen(scene, false);
        assertFalse(tree.isOpen(walls));
        assertFalse(names().contains("gate"));
        assertTrue(tree.isOpen(castle), "projects stay open");
    }

    @Test
    void theQueryParserSplitsTags() {
        TreeModel.Query q = TreeModel.Query.parse("  T:Instance tower  p:Farm big ");
        assertEquals(List.of("instance"), q.types());
        assertEquals("farm", q.project());
        assertEquals("tower big", q.name());
        assertTrue(TreeModel.ofType(gate, "schematic"));
        assertFalse(TreeModel.ofType(gate, "nonsense"));
        gate.setLocks(Node.LOCK_X);
        assertTrue(TreeModel.ofType(gate, "locked"));
    }
}
