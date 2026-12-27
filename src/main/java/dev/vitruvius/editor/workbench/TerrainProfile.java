package dev.vitruvius.editor.workbench;

import com.google.gson.JsonObject;
import java.io.*;
import java.util.*;
import java.util.zip.*;

/** Sparse assembly-local swath. An unknown column never implies a cut or fill. */
public record TerrainProfile(long sampledAtMs,String dimension,int swathHalfWidth,int stride,Map<Long,Column> columns) {
    public static final int NONE=Integer.MIN_VALUE;
    public record Column(int surfaceY,int solidY,int waterY,boolean loaded) {}
    public static final Column UNKNOWN=new Column(NONE,NONE,NONE,false);
    public record Stats(int minSolid,int maxSolid,int maxWater,int loaded,int total) {}
    public TerrainProfile {
        // Map.copyOf uses open addressing. Packed X/Z keys have highly correlated hashes.
        columns=Collections.unmodifiableMap(new HashMap<>(columns));
        if(stride<1 || swathHalfWidth<0 || columns.size()>2000000) throw new IllegalArgumentException("Invalid swath");
    }
    public static long key(int x,int z){return ((long)x<<32)|(z&0xffffffffL);}
    public Column at(int x,int z){return columns.getOrDefault(key(x,z),UNKNOWN);}
    public Stats stats(int x0,int z0,int x1,int z1){
        int lo=Integer.MAX_VALUE,hi=NONE,water=NONE,n=0,total=0;
        for(long x=Math.min(x0,x1);x<=Math.max(x0,x1);x++)
            for(long z=Math.min(z0,z1);z<=Math.max(z0,z1);z++){
                if(++total>2000000) throw new IllegalArgumentException("Swath too large");
                var c=at((int)x,(int)z);
                if(!c.loaded) continue;
                n++;
                if(c.solidY!=NONE) lo=Math.min(lo,c.solidY);
                hi=Math.max(hi,c.solidY);
                water=Math.max(water,c.waterY);
            }
        return new Stats(lo==Integer.MAX_VALUE?NONE:lo,hi,water,n,total);
    }
    public JsonObject toJson(){
        var o=new JsonObject();
        o.addProperty("sampledAtMs",sampledAtMs);
        o.addProperty("dimension",dimension);
        o.addProperty("swathHalfWidth",swathHalfWidth);
        o.addProperty("stride",stride);
        var bytes=new ByteArrayOutputStream();
        try(var out=new DataOutputStream(new DeflaterOutputStream(bytes))){
            out.writeInt(columns.size());
            for(var e:new TreeMap<>(columns).entrySet()){
                var c=e.getValue();
                out.writeLong(e.getKey());
                out.writeInt(c.surfaceY); out.writeInt(c.solidY); out.writeInt(c.waterY); out.writeBoolean(c.loaded);
            }
        }catch(IOException ex){throw new UncheckedIOException(ex);}
        o.addProperty("columns",Base64.getEncoder().encodeToString(bytes.toByteArray()));
        return o;
    }
    // The properties panel and all chunk evaluators share the decoded immutable snapshot.
    private static final Map<String,java.lang.ref.WeakReference<TerrainProfile>> recent=new LinkedHashMap<>();
    public static synchronized TerrainProfile fromJson(JsonObject o){
        if(o==null) return null;
        var map=new HashMap<Long,Column>();
        String encoded=o.get("columns").getAsString();
        var ref=recent.get(encoded);
        var hit=ref==null?null:ref.get();
        if(hit!=null && hit.sampledAtMs==o.get("sampledAtMs").getAsLong() && hit.dimension.equals(o.get("dimension").getAsString())
            && hit.swathHalfWidth==o.get("swathHalfWidth").getAsInt() && hit.stride==o.get("stride").getAsInt()) return hit;
        var bytes=Base64.getDecoder().decode(encoded);
        try(var in=new DataInputStream(new InflaterInputStream(new ByteArrayInputStream(bytes)))){
            int n=in.readInt();
            if(n<0 || n>2000000) throw new IOException("Invalid terrain size");
            for(int i=0;i<n;i++) map.put(in.readLong(),new Column(in.readInt(),in.readInt(),in.readInt(),in.readBoolean()));
            if(in.read()!=-1 || map.size()!=n) throw new IOException("Invalid terrain data");
            var result=new TerrainProfile(o.get("sampledAtMs").getAsLong(),o.get("dimension").getAsString(),
                o.get("swathHalfWidth").getAsInt(),o.get("stride").getAsInt(),map);
            if(recent.size()>=4) recent.remove(recent.keySet().iterator().next());
            recent.put(encoded,new java.lang.ref.WeakReference<>(result));
            return result;
        }catch(IOException ex){throw new IllegalArgumentException("Invalid terrain",ex);}
    }
}
