package dev.vitruvius.editor.world;

import dev.vitruvius.editor.core.*;
import dev.vitruvius.editor.workbench.*;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import java.util.HashMap;
import static dev.vitruvius.editor.workbench.TerrainProfile.*;

public final class WorldTerrainSampler {
    public interface TerrainFallback { Column sample(Vec3i world); }

    public static TerrainProfile sample(ClientLevel level, Transform world, Curve curve, int radius, TerrainFallback fallback){
        var map=new HashMap<Long,Column>();
        var pos=new BlockPos.MutableBlockPos();
        for(var s:AlignmentData.stations(curve,null,new AlignmentData.Settings())){
            for(int d=-radius;d<=radius;d++){
                int x=s.x()-s.dz()*d,z=s.z()+s.dx()*d;
                long key=key(x,z);
                if(map.containsKey(key)) continue;
                var p=world.apply(new Vec3i(x,0,z));
                if(!level.hasChunk(p.x()>>4,p.z()>>4)){
                    map.put(key,fallback==null?UNKNOWN:fallback.sample(p));
                    continue;
                }
                int top=NONE,solid=NONE,water=NONE;
                int start=level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE,p.x(),p.z())-1;
                for(int y=start;y>=level.getMinY();y--){
                    var state=level.getBlockState(pos.set(p.x(),y,p.z()));
                    if(state.isAir()) continue;
                    if(top==NONE) top=y-p.y();
                    if(state.getFluidState().is(FluidTags.WATER) && water==NONE) water=y-p.y();
                    if(state.is(BlockTags.LEAVES) || state.is(BlockTags.LOGS) || state.getCollisionShape(level,pos).isEmpty()) continue;
                    solid=y-p.y();
                    break;
                }
                map.put(key,new Column(top,solid,water,true));
            }
        }
        return new TerrainProfile(System.currentTimeMillis(),level.dimension().identifier().toString(),radius,1,map);
    }
}
