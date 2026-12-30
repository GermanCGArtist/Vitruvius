import java.nio.file.*;
import java.util.*;
import java.lang.reflect.*;
class CheckJoins {
 static Class<?> mc(String n)throws Exception{return Class.forName("net.minecraft."+n);}
 static Object field(Class<?> c,String n)throws Exception{return c.getField(n).get(null);}
 static String attr(String s,String key){return s.split(key+"=")[1].split("[,\\]]")[0];}
 public static void main(String[] args)throws Exception{
  mc("SharedConstants").getMethod("tryDetectVersion").invoke(null);
  mc("server.Bootstrap").getMethod("bootStrap").invoke(null);
  var stair=mc("world.level.block.StairBlock");
  var block=mc("world.level.block.Block");
  var blocks=mc("world.level.block.Blocks");
  var state=mc("world.level.block.state.BlockState");
  var pos=mc("core.BlockPos");
  var getter=mc("world.level.BlockGetter");
  var ctor=pos.getConstructor(int.class,int.class,int.class);
  var shape=stair.getDeclaredMethod("getStairsShape",state,getter,pos);
  shape.setAccessible(true);
  var def=block.getMethod("defaultBlockState");
  var air=def.invoke(field(blocks,"AIR"));
  var set=Arrays.stream(state.getMethods()).filter(m->m.getName().equals("setValue")).findFirst().get();
  for(String file:args){
   Map<Object,Object> grid=new HashMap<>();
   Map<Object,String> expected=new HashMap<>();
   var world=Proxy.newProxyInstance(getter.getClassLoader(),new Class[]{getter},(p,m,a)->grid.getOrDefault(a[0],air));
   for(String line:Files.readAllLines(Path.of(file))){
    if(!line.contains("_stairs["))continue;
    var parts=line.split(" ");
    var pt=ctor.newInstance(Integer.valueOf(parts[0]),Integer.valueOf(parts[1]),Integer.valueOf(parts[2]));
    var st=def.invoke(field(blocks,parts[3].split(":")[1].split("\\[")[0].toUpperCase(Locale.ROOT)));
    st=set.invoke(st,field(stair,"FACING"),field(mc("core.Direction"),attr(line,"facing").toUpperCase(Locale.ROOT)));
    st=set.invoke(st,field(stair,"HALF"),field(mc("world.level.block.state.properties.Half"),attr(line,"half").toUpperCase(Locale.ROOT)));
    grid.put(pt,st);expected.put(pt,attr(line,"shape"));
   }
   int bad=0;
   for(var k:grid.keySet()){
    String actual=shape.invoke(null,grid.get(k),world,k).toString();
    if(!actual.equals(expected.get(k))&&bad++<3)System.out.println(k+" "+expected.get(k)+" vs "+actual);
   }
   System.out.println(file+" "+grid.size()+" stairs; changed="+bad);
   if(bad>0)throw new AssertionError();
  }
 }
}
