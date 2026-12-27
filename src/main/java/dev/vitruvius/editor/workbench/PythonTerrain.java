package dev.vitruvius.editor.workbench;

import java.util.*;
import dev.vitruvius.editor.workbench.PyScript.*;
import static dev.vitruvius.editor.workbench.AlignmentData.*;

record PythonTerrain(TerrainProfile data) implements PyObject {
    public String typeName(){return "terrain";}
    static int num(List<Object> a,int i){return ((Number)a.get(i)).intValue();}
    static Long height(int y){return y==TerrainProfile.NONE?null:(long)y;}
    public Object attribute(String name){
        if(name.equals("has_data")) return data!=null;
        return (Builtin)(a,k)->{
            int x=num(a,0),z=num(a,1);
            var col=data==null?TerrainProfile.UNKNOWN:data.at(x,z);
            return switch(name){
                case "loaded" -> col.loaded();
                case "surface_y" -> height(col.surfaceY());
                case "solid_y" -> height(col.solidY());
                case "water_y" -> height(col.waterY());
                case "stats" -> {
                    if(data==null) yield null;
                    var s=data.stats(x,z,num(a,2),num(a,3));
                    yield new Tuple(Arrays.asList(height(s.minSolid()),height(s.maxSolid()),height(s.maxWater()),(long)s.loaded(),(long)s.total()));
                }
                default -> throw new IllegalArgumentException("Unknown terrain query "+name);
            };
        };
    }

    record Route(PythonNode.Context context) implements PyObject {
        public String typeName(){return "alignment";}
        public Object attribute(String name){
            var d=context.route();
            var cfg=d==null || d.alignment()==null?new Settings():d.alignment();
            var chunk=context.slice();
            var list=chunk==null?AlignmentData.stations(context.curve(),d==null?null:d.terrain(),cfg):chunk.stations();
            return switch(name){
                case "chunk" -> chunk==null?0L:(long)chunk.index();
                case "stations" -> {
                    var rows=new ArrayList<Object>();
                    for(int i=0;i<list.size();i++){
                        var s=list.get(i);
                        var p=i>0?list.get(i-1):chunk==null?null:chunk.before();
                        var q=i+1<list.size()?list.get(i+1):chunk==null?null:chunk.after();
                        rows.add(new Tuple(List.of((long)s.index(),(long)s.x(),(long)s.deckY(),(long)s.z(),
                            (long)s.dx(),(long)s.dz(),s.mode().name(),s.half(),Objects.toString(s.style(),""),
                            p==null?"":p.mode().name(),q==null?"":q.mode().name(),
                            (long)(p==null?s.dx():p.dx()),(long)(p==null?s.dz():p.dz()))));
                    }
                    yield rows;
                }
                case "zones" -> AlignmentData.zones(list).stream().map(z->new Tuple(List.of((long)z.start(),(long)z.end(),z.mode().name(),z.transition().name()))).toList();
                case "grade_steps" -> (long)cfg.gradeRun();
                case "mode_at","deck_y" -> (Builtin)(a,k)->{
                    var s=list.get(num(a,0)-list.getFirst().index());
                    return name.equals("mode_at")?s.mode().name():(long)s.deckY();
                };
                default -> throw new IllegalArgumentException("Unknown alignment query "+name);
            };
        }
    }
}
