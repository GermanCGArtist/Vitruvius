package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.*;
import dev.vitruvius.editor.workbench.GraphEvaluator.*;
import java.util.*;

/** Text inspection uses block coordinates, inclusive in MCP and half-open internally. */
final class GeometryAnalyzer {
    static final Vec3i ONE = new Vec3i(1,1,1);
    static final Vec3i[] DIR = {new Vec3i(1,0,0), new Vec3i(0,0,1), new Vec3i(-1,0,0),
            new Vec3i(0,0,-1), new Vec3i(0,1,0), new Vec3i(0,-1,0)};
    static String xyz(Vec3i p) { return p.x()+","+p.y()+","+p.z(); }
    static String bounds(Box b) { return b == null ? "empty" : "["+xyz(b.min())+","+xyz(b.maxExclusive().sub(ONE))+"]"; }
    static Box add(Box b, Vec3i p) {
        Box block = new Box(p,p.add(ONE));
        return b == null ? block : b.union(block);
    }
    static Box box(Iterable<Vec3i> points) {
        Box b = null;
        for (Vec3i p : points) b = add(b,p);
        return b;
    }
    static String type(Cell c) {
        if (c == null) return "";
        String s = c.state();
        int i = s.indexOf('[');
        return i < 0 ? s : s.substring(0,i);
    }
    static boolean rail(Cell c) {
        String s = type(c);
        return s.endsWith("_wall") || s.endsWith("_fence") || s.endsWith("_pane") || s.endsWith("iron_bars");
    }
    static boolean partial(Cell c) {
        String s = type(c);
        return rail(c) || s.endsWith("_stairs") || s.endsWith("torch") || s.endsWith("glass")
                || s.endsWith("_slab") && !c.state().contains("type=double");
    }

    record Issue(String kind, Box box, int count) {
        String brief() { return kind+" x"+count+" "+bounds(box); }
    }
    record Delta(int plus, int minus, int changed, Box box) {
        public String toString() { return "+"+plus+" -"+minus+" ~"+changed+(box==null?"":" "+bounds(box)); }
    }
    static Delta diff(Geometry before, Geometry after, Box exclude) {
        int plus=0, minus=0, changed=0;
        Box b=null;
        for (var entry : after.blocks.entrySet()) {
            Vec3i p=entry.getKey();
            Cell old=before.blocks.get(p);
            if (entry.getValue().equals(old) || exclude!=null && exclude.contains(p)) continue;
            if (old==null) plus++; else changed++;
            b=add(b,p);
        }
        for (Vec3i p : before.blocks.keySet()) {
            if (after.blocks.containsKey(p) || exclude!=null && exclude.contains(p)) continue;
            minus++;
            b=add(b,p);
        }
        return new Delta(plus,minus,changed,b);
    }

    /** Nearby findings of the same kind form one issue. Avoid joining unrelated merge pairs. */
    private final Map<String,Map<Vec3i,Integer>> points = new LinkedHashMap<>();
    private void hit(String kind, Vec3i p, int n) {
        points.computeIfAbsent(kind,k->new LinkedHashMap<>()).put(p,n);
    }
    List<Issue> scan(Geometry g) { return scan(g,null); }
    private List<Issue> scan(Geometry g,Set<Vec3i> scope) { return scan(g,scope,null); }

    /** Recheck local predicates only within reach of changed cells. Merge provenance can change
     * even if all final states match, so always rebuild that part of the index. */
    List<Issue> scan(Geometry g,Set<Vec3i> scope,Delta delta) {
        Box dirty=delta==null || delta.box()==null?null:expand(delta.box(),3);
        if (delta==null) points.clear();
        else {
            points.keySet().removeIf(k->k.startsWith("overlap "));
            if (dirty!=null) points.values().forEach(m->m.keySet().removeIf(dirty::contains));
        }
        if (g.collisions != null && !g.collisions.isEmpty())
            g.collisions.forEach((p,n)->hit("overlap "+g.sourcesAtCollision.getOrDefault(p,""),p,n));
        else for (Vec3i p : g.overlapPositions) hit("overlap "+g.overlapNodes.getOrDefault(p,""),p,1);
        if (delta==null || dirty!=null) for (var e : g.blocks.entrySet()) {
            Vec3i p=e.getKey();
            if (dirty!=null && !dirty.contains(p) || scope!=null && !scope.contains(p)) continue;
            Cell c=e.getValue();
            String s=type(c);
            boolean barrier=rail(c);
            if (barrier) {
                int links=0;
                for (int i=0;i<4;i++) {
                    Vec3i d=DIR[i], next=p.add(d);
                    if (rail(g.blocks.get(next))) { links++; continue; }
                    if (i>=2 || g.blocks.containsKey(next)) continue;
                    Vec3i far=next.add(d);
                    if (!g.blocks.containsKey(far)) far=far.add(d);
                    if (rail(g.blocks.get(far))) hit("collinear_gap",p,1);
                }
                for (int i : new int[]{1,3}) {
                    Vec3i a=p.add(DIR[0]), b=p.add(DIR[i]);
                    if (!rail(g.blocks.get(a)) && !rail(g.blocks.get(b)) && rail(g.blocks.get(a.add(DIR[i]))))
                        hit("diagonal_gap",p,1);
                }
                if (links==0 && !rail(g.blocks.get(p.add(DIR[4]))) && !rail(g.blocks.get(p.add(DIR[5]))))
                    hit("isolated_post",p,1);
            }
            if (barrier || s.endsWith("torch") || s.endsWith("_stairs") || s.endsWith("_concrete_powder")) {
                boolean gravity=s.endsWith("_concrete_powder");
                boolean supported=!s.endsWith("wall_torch") && g.blocks.containsKey(p.add(DIR[5]));
                for (int i=0;!supported && !gravity && i<4;i++) {
                    if (s.endsWith("torch") && (!s.endsWith("wall_torch") ||
                            !c.state().contains("facing="+List.of("west","north","east","south").get(i)))) continue;
                    supported=g.blocks.containsKey(p.add(DIR[i]));
                }
                if (!supported) hit("floating?",p,1);
            }
        }
        if (scope!=null) points.values().forEach(m->m.keySet().retainAll(scope));
        List<Issue> out=new ArrayList<>();
        points.forEach((kind,positions)->{
            Map<Vec3i,Integer> remaining=kind.startsWith("overlap ")?positions:new LinkedHashMap<>(positions);
            ArrayDeque<Vec3i> queue=new ArrayDeque<>();
            while (!remaining.isEmpty()) {
                Vec3i seed=remaining.keySet().iterator().next();
                queue.add(seed);
                int count=remaining.remove(seed);
                Box b=null;
                while (!queue.isEmpty()) {
                    Vec3i p=queue.remove();
                    b=add(b,p);
                    for (Vec3i d:DIR) {
                        Vec3i near=p;
                        for (int r=1;r<=2;r++) {
                            near=near.add(d);
                            Integer n=remaining.remove(near);
                            if (n!=null) { queue.add(near); count+=n; }
                        }
                    }
                }
                out.add(new Issue(kind,b,count));
            }
        });
        out.sort(Comparator.comparingInt(Issue::count).reversed());
        return out;
    }

    record Rule(String check, String group, String other, int min, double max, String facing) {
        Rule {
            if (!Set.of("continuity","connectivity","interior","clearance","intersection","orientation","symmetry","floating","overlaps").contains(check))
                throw new IllegalArgumentException("Unknown check "+check);
            if (check.equals("intersection") && (group==null || other==null)) throw new IllegalArgumentException("Specify group and other");
            if (check.equals("orientation") && (facing==null || facing.isBlank())) throw new IllegalArgumentException("Specify facing");
            if (min<0 || min>512 || !Double.isFinite(max) || max<0 || max>1) throw new IllegalArgumentException("min 0..512, max 0..1");
        }
        String report(Geometry g, Box clip, List<Issue> issues) {
            Set<Vec3i> selected=group==null ? g.blocks.keySet() : g.groups.get(group);
            String label=check+(group==null?"":" "+group);
            if (selected==null || other!=null && !g.groups.containsKey(other)) return "FAIL "+label+" missing group";
            Set<Vec3i> cells=new LinkedHashSet<>();
            for (Vec3i p:selected) if (g.blocks.containsKey(p) && (clip==null || clip.contains(p))) cells.add(p);
            if (cells.isEmpty()) return "FAIL "+label+" empty";
            int n=0;
            Box b=null;
            switch (check) {
                case "connectivity" -> {
                    ArrayDeque<Vec3i> q=new ArrayDeque<>();
                    while (!cells.isEmpty()) {
                        Vec3i seed=cells.iterator().next();
                        if (++n>1) b=add(b,seed);
                        cells.remove(seed);
                        q.add(seed);
                        while (!q.isEmpty()) {
                            Vec3i p=q.remove();
                            for (Vec3i d:DIR) if (cells.remove(p.add(d))) q.add(p.add(d));
                        }
                    }
                    return (n==1?"PASS ":"FAIL ")+label+" components="+n+(b==null?"":" "+bounds(b));
                }
                case "continuity","floating","overlaps" -> {
                    if (group!=null || clip!=null) {
                        GeometryAnalyzer scoped=new GeometryAnalyzer();
                        issues=scoped.scan(g,cells);
                    }
                    for (Issue i:issues) {
                        boolean match=switch(check) {
                            case "continuity" -> i.kind.endsWith("_gap") || i.kind.equals("isolated_post");
                            case "floating" -> i.kind.equals("floating?");
                            default -> i.kind.startsWith("overlap ");
                        };
                        if (!match || clip!=null && i.box.intersect(clip).isEmpty()) continue;
                        n+=i.count;
                        b=b==null ? i.box : b.union(i.box);
                    }
                }
                default -> {
                    Box extent=box(cells);
                    for (Vec3i p:cells) {
                        Cell c=g.blocks.get(p);
                        boolean bad=switch(check) {
                            case "intersection" -> g.groups.get(other).contains(p);
                            case "orientation" -> !c.state().contains("facing="+facing);
                            case "symmetry" -> !cells.contains(p.with(0,extent.min().x()+extent.maxExclusive().x()-1-p.x()));
                            case "clearance" -> {
                                if (cells.contains(p.add(DIR[4]))) yield false;
                                boolean blocked=false;
                                for (int y=1;y<=min;y++) if (g.blocks.containsKey(p.with(1,p.y()+y))) { blocked=true; break; }
                                yield blocked;
                            }
                            case "interior" -> {
                                boolean solid=!partial(c);
                                for (Vec3i d:DIR) {
                                    Cell near=g.blocks.get(p.add(d));
                                    if (near==null || partial(near)) { solid=false; break; }
                                }
                                yield solid;
                            }
                            default -> throw new IllegalStateException(check);
                        };
                        if (bad) { n++; b=add(b,p); }
                    }
                }
            }
            boolean pass=check.equals("interior") ? n<=max*cells.size() : n==0;
            return (pass?"PASS ":"FAIL ")+label+" "+n+(check.equals("interior")?"/"+cells.size():"")+(b==null?"":" "+bounds(b));
        }
    }
    static Box expand(Box b,int n) {
        Vec3i d=new Vec3i(n,n,n);
        return new Box(b.min().sub(d),b.maxExclusive().add(d));
    }
}
