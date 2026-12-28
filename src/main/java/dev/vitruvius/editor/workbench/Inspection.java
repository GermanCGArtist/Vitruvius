package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.*;
import dev.vitruvius.editor.workbench.GraphEvaluator.*;
import java.util.*;
import static dev.vitruvius.editor.workbench.GeometryAnalyzer.*;

/** Last two evaluations of the displayed node. Never share findings across documents or scopes. */
final class Inspection {
    Geometry current, previous;
    Delta delta;
    private Object owner;
    private List<String> scope;
    private String node;
    private int serial;
    private final GeometryAnalyzer analyzer=new GeometryAnalyzer();
    Map<Integer,Issue> issues = new LinkedHashMap<>();
    private List<String> failures=List.of();

    String update(Object root, WorkbenchTools.Snapshot s, Geometry g, boolean edit) {
        AssemblyGraph level=s.root();
        for (String id:s.scope()) level=level.find(id).assembly;
        if (root!=owner || !s.scope().equals(scope) || !s.nodeId().equals(node)) {
            current=previous=null;
            delta=null;
            issues.clear();
            failures=List.of();
        }
        owner=root;
        scope=s.scope();
        node=s.nodeId();
        Delta change=current==null?null:diff(current,g,null);
        if (change!=null && (edit || change.box()!=null)) {
            previous=current;
            delta=change;
        }
        current=g;
        List<Issue> scan=analyzer.scan(g,null,change);
        Map<String,Integer> ids=new HashMap<>();
        issues.forEach((id,i)->ids.put(i.kind()+":"+xyz(i.box().min()),id));
        Map<Integer,Issue> next=new LinkedHashMap<>();
        List<String> changes=new ArrayList<>();
        int added=0;
        for (Issue i:scan) {
            Integer id=ids.get(i.kind()+":"+xyz(i.box().min()));
            if (id==null) { id=++serial; added++; }
            if (!i.equals(issues.get(id)) && changes.size()<3) changes.add("#"+id+" "+i.brief());
            next.put(id,i);
        }
        int resolved=issues.size()+added-next.size();
        issues=next;
        List<String> failed=new ArrayList<>();
        if (level.inspectionRules!=null) for (Rule rule:level.inspectionRules) {
            try {
                String report=rule.report(g,null,scan);
                if (report.startsWith("FAIL")) failed.add(report);
            } catch (RuntimeException ex) { failed.add("FAIL invalid inspection rule"); }
        }
        StringBuilder text=new StringBuilder(delta==null?"baseline":delta.toString());
        text.append(" | issues=").append(next.size()).append(" new=").append(added).append(" resolved=").append(resolved);
        if (!failed.isEmpty()) text.append(" failed=").append(failed.size());
        for (String f:failed) if (!failures.contains(f)) text.append("\n").append(f);
        long cleared=failures.stream().filter(f->!failed.contains(f)).count();
        if (cleared>0) text.append(" cleared_reports=").append(cleared);
        failures=failed;
        for (String c:changes) text.append("\n").append(c);
        return text.toString();
    }

    String list(Box clip,int offset) {
        List<String> rows=new ArrayList<>(failures);
        issues.forEach((id,i)->{
            if (clip==null || clip.intersect(i.box()).isPresent()) rows.add("#"+id+" "+i.brief());
        });
        return "findings="+rows.size()+"\n"+String.join("\n",rows.stream().skip(offset).limit(10).toList());
    }

    static Geometry crop(Geometry g, Box clip) {
        if (clip==null) return g;
        Geometry out=new Geometry();
        g.blocks.forEach((p,c)->{ if (clip.contains(p)) out.blocks.put(p,c); });
        return out;
    }

    /** Encode sparse scan lines without walking the empty space between distant blocks. */
    static String slice(Geometry g, Box clip, String axis, Integer at, int offset) {
        int normal="xyz".indexOf(axis);
        if (axis.length()!=1 || normal<0) throw new IllegalArgumentException("axis x, y or z");
        int u=normal==0?2:0, v=normal==1?2:1;
        Box b=clip==null?g.bounds():clip;
        int plane=at==null?b.min().get(normal)+b.size().get(normal)/2:at;
        Map<Integer,TreeMap<Integer,String>> rows=new TreeMap<>(Comparator.reverseOrder());
        for (var entry:g.blocks.entrySet()) {
            Vec3i p=entry.getKey();
            if (p.get(normal)!=plane || !b.contains(p)) continue;
            rows.computeIfAbsent(p.get(v),k->new TreeMap<>()).put(p.get(u),entry.getValue().state().replace("minecraft:",""));
        }
        StringBuilder result=new StringBuilder(axis+"="+plane+" rows="+"xyz".charAt(v)+" runs="+"xyz".charAt(u)+" (omitted=air)");
        int index=0;
        for (var row:rows.entrySet()) {
            int start=0,end=0;
            String state=null;
            for (var cell:row.getValue().entrySet()) {
                int x=cell.getKey();
                if (state!=null && x==end+1 && state.equals(cell.getValue())) { end=x; continue; }
                if (state!=null && index++>=offset) run(result,row.getKey(),start,end,state);
                if (index>=offset+64) return result+"\nnext offset="+index;
                start=end=x;
                state=cell.getValue();
            }
            if (state!=null && index++>=offset) run(result,row.getKey(),start,end,state);
            if (index>=offset+64) return result+"\nnext offset="+index;
        }
        return result.toString();
    }
    private static void run(StringBuilder out,int row,int start,int end,String state) {
        out.append("\n").append(row).append(" ").append(start);
        if (start!=end) out.append("..").append(end);
        out.append(" ").append(state);
    }
}
