package dev.vitruvius.editor.core;

import java.util.*;
import java.util.regex.Pattern;

public final class ComponentGroups {
    /** How procedural assembly output blocks are partitioned into scene component parts. */
    public enum GroupingMode {
        AUTHORED("Authored"),
        BLOCK_ID("Block ID"),
        FULL_STATE("Full State");

        public final String label;
        GroupingMode(String label) { this.label = label; }
    }

    /** Counts blocks by stripped block ID across a procedural geometry output. */
    public static Map<String, Integer> materialTotals(dev.vitruvius.editor.workbench.GraphEvaluator.Geometry geo) {
        Map<String, Integer> totals = new TreeMap<>();
        if (geo == null) return totals;
        for (var cell : geo.blocks.values()) {
            String state = cell.state();
            int br = state.indexOf('[');
            String id = br >= 0 ? state.substring(0, br) : state;
            totals.merge(id, 1, Integer::sum);
        }
        return totals;
    }

    public record ComponentVisibility(Set<String> hidden,Set<String> shown,Set<String> excluded){
        public static final ComponentVisibility EMPTY=new ComponentVisibility(Set.of(),Set.of(),Set.of());
        public ComponentVisibility {
            hidden=Set.copyOf(hidden); shown=Set.copyOf(shown); excluded=Set.copyOf(excluded);
        }
    }
    public static boolean isVisible(Node node,String path){return allowed(node,path,false);}
    public static boolean isExported(Node node,String path){return allowed(node,path,true);}
    private static boolean allowed(Node node,String path,boolean export){
        if(path==null || path.isEmpty()) return true;
        for(var n=node;n!=null;n=n.parent()){
            var v=n.componentVisibility();
            if(v==ComponentVisibility.EMPTY) continue;
            for(String p=path;;){
                if(export){
                    if(v.excluded.contains(p)) return false;
                }else{
                    if(v.shown.contains(p)) return true;
                    if(v.hidden.contains(p)) return false;
                }
                int cut=p.lastIndexOf('/');
                if(cut<0) break;
                p=p.substring(0,cut);
            }
        }
        return true;
    }
    public enum Kind { BLOCK_PATTERN,Y_RANGE,BOX }
    public record Rule(String path,Kind kind,String pattern,int minY,int maxY,Box box) {
        java.util.function.BiPredicate<String,Vec3i> compile(){
            return switch(kind){
                case Y_RANGE -> (b,p)->p.y()>=minY && p.y()<=maxY;
                case BOX -> (b,p)->box.contains(p);
                case BLOCK_PATTERN -> {
                    var glob=Pattern.compile(Pattern.quote(pattern).replace("*","\\E.*\\Q"));
                    yield (b,p)->glob.matcher(b).matches();
                }
            };
        }
    }
    public static String material(String state){
        int i=state.indexOf('[');
        String id=i<0?state:state.substring(0,i);
        if(id.contains("torch")||id.contains("lantern")||id.contains("light")) return "Lighting";
        if(id.contains("fence")||id.endsWith("_wall")||id.endsWith("bars")) return "Walls & Fences";
        if(id.contains("white_concrete")||id.contains("yellow_concrete")) return "Markings";
        if(id.contains("dirt")||id.contains("grass")||id.contains("sand")) return "Terrain";
        if(id.contains("basalt")||id.contains("slab")||id.contains("stairs")) return "Surface";
        if(id.contains("stone")||id.contains("brick")||id.contains("concrete")) return "Structural";
        return "Other";
    }
    public static java.util.function.BiFunction<String,Vec3i,String> classifier(List<Rule> rules,boolean auto){
        var tests=rules.stream().map(Rule::compile).toList();
        return (b,p)->{
            for(int i=0;i<tests.size();i++) if(tests.get(i).test(b,p)) return rules.get(i).path;
            return auto?material(b):"Other";
        };
    }
    public interface MetadataLookup { Map<String,Integer> counts(Node node); }
    public static Map<String,Integer> aggregate(Node root,MetadataLookup lookup){
        var result=new TreeMap<String,Integer>();
        for(var n:root.subtree()) lookup.counts(n).forEach((p,count)->result.merge(p,count,Integer::sum));
        return result;
    }
}
