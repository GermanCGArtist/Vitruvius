package dev.vitruvius.editor.mc;

import dev.vitruvius.editor.core.*;
import dev.vitruvius.editor.workbench.*;
import java.util.*;
import java.nio.file.*;
import java.io.IOException;

/** Split once per source revision and rule set. Visibility is deliberately outside this key. */
public final class MaterialParts {
    private static final long STAT_TTL_NS = 1_000_000_000L;
    private record Entry(Path file,long modified,long checkedNs,boolean auto,List<ComponentGroups.Rule> rules,List<ObjectNode> parts){}
    private static final Map<ObjectNode,Entry> cache=new WeakHashMap<>();
    public static synchronized List<ObjectNode> parts(ObjectNode owner,Path file){
        if(file==null || !owner.autoGroupByMaterial() && !owner.extra().has("componentRules")) return List.of();
        try{
            var old=cache.get(owner);
            var rules=owner.componentRules();
            boolean auto=owner.autoGroupByMaterial();
            long now=System.nanoTime();
            if(old!=null && old.file.equals(file) && old.auto==auto && old.rules.equals(rules) && now-old.checkedNs<STAT_TTL_NS) return old.parts;
            long modified=Files.getLastModifiedTime(file).toMillis();
            if(old!=null && old.file.equals(file) && old.modified==modified && old.auto==auto && old.rules.equals(rules)){
                cache.put(owner,new Entry(file,modified,now,auto,rules,old.parts));
                return old.parts;
            }
            var geo=WorkbenchFiles.schematic(file);
            var classify=ComponentGroups.classifier(rules,auto);
            geo.blocks.forEach((p,b)->geo.groups.computeIfAbsent(classify.apply(b.state(),p),k->new LinkedHashSet<>()).add(p));
            var parts=SceneOutput.splitBlocks(geo,file.getParent(),owner.name(),owner.id().toString());
            cache.put(owner,new Entry(file,modified,now,auto,rules,parts));
            return parts;
        }catch(IOException ex){return List.of();}
    }
}
