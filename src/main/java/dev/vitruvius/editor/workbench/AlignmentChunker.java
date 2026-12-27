package dev.vitruvius.editor.workbench;

import java.util.*;
import static dev.vitruvius.editor.workbench.AlignmentData.*;

public final class AlignmentChunker {
    public record Slice(int index,List<StationSample> stations,StationSample before,StationSample after) {
        public Slice { stations=List.copyOf(stations); }
    }
    public static List<Slice> split(List<StationSample> all,Settings settings){
        var chunks=new ArrayList<Slice>();
        for(int i=0;i<all.size();i+=settings.chunkSize()){
            int end=Math.min(i+settings.chunkSize(),all.size());
            chunks.add(new Slice(chunks.size(),all.subList(i,end),i==0?null:all.get(i-1),end==all.size()?null:all.get(end)));
        }
        return chunks;
    }
}
