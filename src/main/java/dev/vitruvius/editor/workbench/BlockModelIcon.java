package dev.vitruvius.editor.workbench;

import dev.vitruvius.ThumbnailCompat;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.view.BlockIcons;
import dev.vitruvius.shape.gui.ThumbnailMesh;
import dev.vitruvius.shape.mc.BlockParsing;
import imgui.ImDrawList;
import imgui.ImGui;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.CarvedPumpkinBlock;
import net.minecraft.world.level.block.CropBlock;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Projects the visible block model faces with their original vertex UVs. */
public final class BlockModelIcon {
    private static final float AXIS = (float)Math.sqrt(.5);
    private static final float TILT = .5f;
    private static final float VERTICAL = (float)Math.sqrt(1-TILT*TILT);
    private static final int[] VISIBLE_FACES = {1,3,5};
    private static final int MAX_CACHE = 1024;

    private record Face(float[] xy, float depth, ThumbnailMesh.Quad quad) {}
    private record Icon(List<Face> faces, float centerX, float centerY, float size) {}
    private final Map<String,Icon> icons = new java.util.LinkedHashMap<>(128, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Icon> eldest) { return size() > MAX_CACHE; }
    };
    private long texture;

    public void draw(ImDrawList draw, String block, float x, float y, float side) {
        long atlas = BlockIcons.atlas();
        if (atlas != texture) {
            texture = atlas;
            icons.clear();
        }
        Icon icon = icons.computeIfAbsent(block,BlockModelIcon::build);
        float scale = side/icon.size();
        for (Face face : icon.faces()) {
            float[] xy = face.xy();
            float x0 = x+side/2+(xy[0]-icon.centerX())*scale, y0 = y+side/2+(xy[1]-icon.centerY())*scale;
            float x1 = x+side/2+(xy[2]-icon.centerX())*scale, y1 = y+side/2+(xy[3]-icon.centerY())*scale;
            float x2 = x+side/2+(xy[4]-icon.centerX())*scale, y2 = y+side/2+(xy[5]-icon.centerY())*scale;
            float x3 = x+side/2+(xy[6]-icon.centerX())*scale, y3 = y+side/2+(xy[7]-icon.centerY())*scale;
            ThumbnailMesh.Quad quad = face.quad();
            float[] uv = quad.uv();
            boolean textured = atlas != 0 && uv != null;
            int rgb = textured ? quad.tint() : quad.flatColor();
            float shade = quad.shade()/255;
            int color = ImGui.getColorU32(((rgb>>16)&255)*shade,((rgb>>8)&255)*shade,(rgb&255)*shade,1);
            if (textured) draw.addImageQuad(atlas,x0,y0,x1,y1,x2,y2,x3,y3,
                    uv[0],uv[1],uv[2],uv[3],uv[4],uv[5],uv[6],uv[7],color);
            else draw.addQuadFilled(x0,y0,x1,y1,x2,y2,x3,y3,color);
        }
    }

    private static Icon build(String id) {
        List<Face> faces = new ArrayList<>();
        var state = BlockParsing.parse(id);
        if (state != null) {
            if (state.getBlock() instanceof CropBlock crop) state = crop.getStateForAge(crop.getMaxAge());
            if (state.getBlock() instanceof CarvedPumpkinBlock) state = state.setValue(CarvedPumpkinBlock.FACING,Direction.SOUTH);
            id = BlockStateParser.serialize(state);
            var other = BlockParts.companion(state);
            if (other != null) collect(faces,ThumbnailCompat.resolveBlock(BlockStateParser.serialize(other.state())),other.offset());
        }
        collect(faces,ThumbnailCompat.resolveBlock(id),Vec3i.ZERO);
        if (faces.isEmpty()) return new Icon(List.of(),0,0,1);
        faces.sort(Comparator.comparingDouble(Face::depth));
        float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
        for (Face face : faces) {
            for (int i=0;i<8;i+=2) {
                minX = Math.min(minX,face.xy()[i]);
                maxX = Math.max(maxX,face.xy()[i]);
                minY = Math.min(minY,face.xy()[i+1]);
                maxY = Math.max(maxY,face.xy()[i+1]);
            }
        }
        return new Icon(faces,(minX+maxX)/2,(minY+maxY)/2,Math.max(1,Math.max(maxX-minX,maxY-minY)));
    }

    private static void collect(List<Face> faces, ThumbnailMesh.Block model, Vec3i offset) {
        for (int side : VISIBLE_FACES) for (var quad : model.culled()[side]) faces.add(project(quad,offset));
        for (var quad : model.unculled()) faces.add(project(quad,offset));
    }

    private static Face project(ThumbnailMesh.Quad quad, Vec3i offset) {
        float[] xy = new float[8];
        float depth = 0;
        for (int i=0;i<4;i++) {
            float px = quad.pos()[i*3]+offset.x(), py = quad.pos()[i*3+1]+offset.y(), pz = quad.pos()[i*3+2]+offset.z();
            float along = (px+pz)*AXIS;
            xy[i*2] = (px-pz)*AXIS;
            xy[i*2+1] = along*TILT-py*VERTICAL;
            depth += along*VERTICAL+py*TILT;
        }
        return new Face(xy,depth,quad);
    }
}
