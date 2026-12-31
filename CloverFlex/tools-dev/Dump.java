import java.nio.file.*;
import java.util.*;
import java.io.*;
class Dump {
 public static void main(String[] args) throws Exception {
 String p="dev.vitruvius.editor.";
 Object f=Class.forName(p+"io.AssemblyIo").getMethod("read",Path.class).invoke(null,Path.of(args[0]));
 Object graph=f.getClass().getField("graph").get(f);
 Class<?> e=Class.forName(p+"workbench.GraphEvaluator");
 Object evaluator=e.getConstructor(graph.getClass(),Class.forName(e.getName()+"$Sources")).newInstance(graph,null);
 if(args.length>2){
  Class<?> parser=Class.forName("com.google.gson.JsonParser");
  Object json=parser.getMethod("parseString",String.class).invoke(null,Files.readString(Path.of(args[2])));
  if(args.length>3){
   Object obj=json.getClass().getMethod("getAsJsonObject").invoke(json);
   var params=(Map<?,?>)obj.getClass().getMethod("asMap").invoke(obj);
   evaluator=e.getConstructor(graph.getClass(),Class.forName(e.getName()+"$Sources"),Map.class).newInstance(graph,null,params);
  }else{
  Object data=Class.forName(p+"workbench.RouteModel").getMethod("fromJson",Class.forName("com.google.gson.JsonElement")).invoke(null,json);
  e.getMethod("routePaint",data.getClass()).invoke(evaluator,data);
  }
 }
 Object g=e.getMethod("evaluate",String.class).invoke(evaluator,graph.getClass().getField("output").get(graph));
 Object notes=g.getClass().getField("notes").get(g);
 for(String field:List.of("routes","paintChannels")){
   var list=(Collection<?>)notes.getClass().getField(field).get(notes);
   System.out.println(field+"="+list.size());
   if(args.length>2 && list.size()!=(field.equals("routes")?(args.length>4?Integer.parseInt(args[4]):12):5))throw new Error(field);
 }
 List<?> regions=(List<?>)g.getClass().getField("regions").get(g);
 Files.write(Path.of(args[1]+".regions"),regions.stream().map(Object::toString).toList());
 System.out.println("regions="+regions.size());
 Map<?,?> b=(Map<?,?>)g.getClass().getField("blocks").get(g);
 Map<?,?> groups=(Map<?,?>)g.getClass().getField("groups").get(g);
 Set<Object> seen=new HashSet<>();
 for(var entry:groups.entrySet()){
   var members=(Set<?>)entry.getValue();
   System.out.println(entry.getKey()+" "+members.size());
   for(Object k:members) if(!seen.add(k))throw new Error("duplicate");
 }
 if (!groups.isEmpty() && !seen.equals(b.keySet()))throw new Error("coverage");
 var pos=b.keySet().iterator().next().getClass();
 var x=pos.getMethod("x");var y=pos.getMethod("y");var z=pos.getMethod("z");var state=b.values().iterator().next().getClass().getMethod("state");
 try(var out=new PrintWriter(args[1])){
 for(var k:b.keySet())out.println(x.invoke(k)+" "+y.invoke(k)+" "+z.invoke(k)+" "+state.invoke(b.get(k)));
 }
 }
}
