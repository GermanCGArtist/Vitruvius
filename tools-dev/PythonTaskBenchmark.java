import dev.vitruvius.editor.workbench.PythonNode;
import java.util.*;

// JDK 25: java -Xmx2g -cp <vitruvius.jar> tools-dev/PythonTaskBenchmark.java
class PythonTaskBenchmark {
    public static void main(String[] args) {
        benchmark("Tower", 24, """
                y = task_index * 6
                for x in range(80):
                    for z in range(80):
                        edge = min(x,z,79-x,79-z)
                        geo.set(x,y,z,'quartz_block' if (x+z)%8==0 else 'stone')
                        if edge == 0:
                            material = 'stone_bricks' if (x+z)%5==0 else 'glass'
                            geo.fill(x,y+1,z,x,y+5,z,material)
                        elif x%10==0 and z%10==0:
                            geo.fill(x,y+1,z,x,y+5,z,'iron_block')
                print(task_index,geo.count())
                """);
        benchmark("Forest", 32, """
                import random
                for tree in range(8):
                    i = task_index*8 + tree
                    x,z = i%16*16+random.randint(-1,1), i//16*16+random.randint(-1,1)
                    h = random.randint(14,24)
                    for y in range(4,h+1):
                        r = min(6,1+(h-y)//3)
                        for dx in range(-r,r+1):
                            for dz in range(-r,r+1):
                                if dx*dx+dz*dz <= r*r and random.random()<0.83:
                                    geo.set(x+dx,y,z+dz,'spruce_leaves')
                    geo.fill(x,0,z,x,h-1,z,'spruce_log')
                    geo.add_to_group('roots',x,0,z)
                print(task_index,geo.count())
                """);
    }

    private static void benchmark(String name, int tasks, String script) {
        int[] widths={1,2,4};
        long[][] times=new long[3][7];
        PythonNode.Result baseline=null;
        for (int round=-2;round<7;round++) for (int j=0;j<3;j++) {
            int k=Math.floorMod(round+j,3);
            String code="# @parallel "+tasks+" workers="+widths[k]+"\n"+script;
            long start=System.nanoTime();
            var result=PythonNode.run(code,null,null,0,0,0,1234,null);
            if (round>=0) times[k][round]=System.nanoTime()-start;
            if (baseline==null) baseline=result;
            var a=baseline.geometry();
            var b=result.geometry();
            if (!baseline.printed().equals(result.printed()) ||
                    !Arrays.equals(a.blocks.entrySet().toArray(),b.blocks.entrySet().toArray()) ||
                    !a.groups.equals(b.groups)) throw new AssertionError("Non-deterministic "+name);
        }
        for (int k=0;k<3;k++) {
            Arrays.sort(times[k]);
            System.out.printf(Locale.ROOT,"%s %,d blocks, %d requested workers, median %.1f ms%n",
                    name,baseline.geometry().blocks.size(),widths[k],times[k][3]/1e6);
        }
    }
}
