package dev.vitruvius.editor.mc;

import dev.vitruvius.editor.core.*;
import dev.vitruvius.editor.workbench.*;
import java.util.*;
import java.nio.file.*;
import java.io.IOException;

/** Split once per source revision and rule set. Visibility is deliberately outside this key. */
public final class MaterialParts {
    private record Entry(Path file,long modified,boolean auto,List<ComponentGroups.Rule> rules,List<ObjectNode> parts){}
    private static final Map<ObjectNode,Entry> cache=new WeakHashMap<>();
    public static synchronized List<ObjectNode> parts(ObjectNode owner,Path file){
        if(file==null || !owner.autoGroupByMaterial() && !owner.extra().has("componentRules")) return List.of();
        try{
            var old=cache.get(owner);
            long modified=Files.getLastModifiedTime(file).toMillis();
            var rules=owner.componentRules();
            boolean auto=owner.autoGroupByMaterial();
            if(old!=null && old.file.equals(file) && old.modified==modified && old.auto==auto && old.rules.equals(rules)) return old.parts;
            var geo=WorkbenchFiles.schematic(file);
            var classify=ComponentGroups.classifier(rules,auto);
            geo.blocks.forEach((p,b)->geo.groups.computeIfAbsent(classify.apply(b.state(),p),k->new LinkedHashSet<>()).add(p));
            var parts=SceneOutput.splitBlocks(geo,file.getParent(),owner.name(),owner.id().toString());
            cache.put(owner,new Entry(file,modified,auto,rules,parts));
            return parts;
        }catch(IOException ex){return List.of();}
    }
}
