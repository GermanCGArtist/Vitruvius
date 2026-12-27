package dev.vitruvius.editor.core;

import java.util.*;
import dev.vitruvius.editor.io.ProjectIo;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static dev.vitruvius.editor.core.ComponentGroups.*;

class ComponentGroupsTest {
    @Test void cascade() throws Exception {
        var project=new ProjectNode("test");
        var folder=new FolderNode("roads");
        project.addChild(folder);
        for(int i=0;i<500;i++) folder.addChild(new ObjectNode("part","a.litematic"));
        assertFalse(ProjectIo.toJson(project).contains("componentVisibility"));
        folder.setComponentVisibility(new ComponentVisibility(Set.of("Road"),Set.of(),Set.of("Road/Fence")));
        var obj=(ObjectNode)folder.children().getFirst();
        assertFalse(isVisible(obj,"Road/Fence"));
        obj.setComponentVisibility(new ComponentVisibility(Set.of(),Set.of("Road/Fence"),Set.of()));
        assertTrue(isVisible(obj,"Road/Fence"));
        assertFalse(isExported(obj,"Road/Fence"));
        assertEquals(500,aggregate(folder,n->n instanceof ObjectNode?Map.of("Road",1):Map.of()).get("Road"));
        obj.setAutoGroupByMaterial(true);
        obj.setComponentRules(List.of(new Rule("Fence",Kind.BLOCK_PATTERN,"*wall*",0,0,null)));
        var classify=classifier(obj.componentRules(),true);
        assertEquals("Fence",classify.apply("minecraft:stone_wall",Vec3i.ZERO));
        assertEquals("Lighting",classify.apply("minecraft:torch",Vec3i.ZERO));
        assertTrue(project.structurallyEquals(ProjectIo.fromJson(ProjectIo.toJson(project))));
    }
}
