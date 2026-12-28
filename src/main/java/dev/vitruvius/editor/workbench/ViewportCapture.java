package dev.vitruvius.editor.workbench;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.textures.FilterMode;
import dev.vitruvius.ThumbnailCompat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.renderer.*;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryUtil;
import java.nio.ByteBuffer;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/** Render-thread only. Use the same exposed model faces, order, texture atlas and shading as SolidView. */
final class ViewportCapture {
    private static final RenderPipeline PIPELINE=RenderPipeline.builder(RenderPipelines.GUI_TEXTURED_SNIPPET)
            .withLocation(Identifier.fromNamespaceAndPath("vitruvius","pipeline/inspection"))
            .withVertexBinding(0,DefaultVertexFormat.POSITION_TEX_COLOR)
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withCull(false).build();

    private static FaceSet.Camera angle(String preset) {
        double yaw=0,pitch=0;
        switch (preset) {
            case "top" -> pitch=90;
            case "bottom" -> pitch=-90;
            case "side" -> yaw=90;
            case "front" -> {}
            default -> {
                if (preset.matches("iso_(bottom_)?(se|sw|nw|ne)")) {
                    yaw=(preset.endsWith("e")?1:-1)*(preset.contains("_n")?135:45);
                    pitch=preset.contains("bottom")?-35:35;
                } else {
                    String[] degrees=preset.split(",");
                    if (degrees.length!=2) throw new IllegalArgumentException("Expected view preset or yaw,pitch");
                    yaw=Double.parseDouble(degrees[0]);
                    pitch=Double.parseDouble(degrees[1]);
                    if (!Double.isFinite(yaw) || !(Math.abs(pitch)<=90)) throw new IllegalArgumentException("Invalid camera");
                }
            }
        }
        return new FaceSet.Camera(Math.toRadians(yaw),Math.toRadians(pitch));
    }

    static CompletableFuture<byte[]> capture(GraphEvaluator.Geometry g,String preset,int size,SolidView live) {
        RenderSystem.assertOnRenderThread();
        boolean player=preset.equals("player");
        FaceSet.Camera camera=player?live.captureAngle():angle(preset);
        FaceSet.Eye eye=player?live.captureEye():null;
        if (g.blocks.size()>500000) throw new IllegalArgumentException("Crop to at most 500000 blocks");
        var faces=FaceSet.exposed(g.blocks,GraphEvaluator.Cell::state,ThumbnailCompat::resolveBlock);
        FaceSet.View ortho=eye==null?FaceSet.view(faces,camera,0):null;
        FaceSet.Perspective perspective=eye!=null?FaceSet.perspective(faces,eye):null;
        int n=ortho!=null?ortho.count:perspective.count;
        if (n==0 || n>1500000) throw new IllegalArgumentException("Empty or excessive face count. Try a different crop.");
        float[] x=ortho!=null?ortho.u:perspective.x, y=ortho!=null?ortho.v:perspective.y;
        double cx=0,cy=0,width,height;
        if (eye!=null) {
            width=eye.tanX()*2;
            height=eye.tanY()*2;
        } else if (player) {
            double[] frame=live.captureFrame();
            cx=frame[0]; cy=frame[1]; width=frame[2]; height=frame[3];
        } else {
            float l=x[0],r=l,b=y[0],t=b;
            for (int i=1;i<4*n;i++) {
                l=Math.min(l,x[i]); r=Math.max(r,x[i]); b=Math.min(b,y[i]); t=Math.max(t,y[i]);
            }
            cx=(l+r)/2; cy=(b+t)/2;
            width=Math.max(1,r-l)*1.06; height=Math.max(1,t-b)*1.06;
        }
        double scale=size/Math.max(width,height);
        if (!Double.isFinite(scale) || scale<=0) throw new IllegalStateException("Frame the Workbench first");
        int w=Math.max(1,(int)Math.round(scale*width)),h=Math.max(1,(int)Math.round(scale*height));
        ByteBuffer data=MemoryUtil.memAlloc(4*n*24);
        try {
            for (int i=0;i<n;i++) {
                int f=ortho!=null?ortho.face[i]:perspective.face[i];
                var quad=faces.quads.get(faces.quad[f]);
                float[] uv=quad.uv();
                int rgb=uv==null?quad.flatColor():quad.tint();
                for (int k=0;k<4;k++) {
                    int at=4*i+k;
                    data.putFloat((float)(w*.5+(x[at]-cx)*scale)).putFloat((float)(h*.5-(y[at]-cy)*scale)).putFloat(0);
                    for (int j=0;j<2;j++) {
                        if (uv==null) data.putFloat(0);
                        else if (ortho!=null) data.putFloat(uv[2*k+j]);
                        else {
                            float a=uv[2*perspective.from[at]+j],z=uv[2*perspective.to[at]+j];
                            data.putFloat(a+(z-a)*perspective.t[at]);
                        }
                    }
                    for (int shift=16;shift>=0;shift-=8) data.put((byte)(((rgb>>shift)&255)*quad.shade()));
                    data.put((byte)255);
                }
            }
            return draw(data.flip(),n,w,h);
        } finally { MemoryUtil.memFree(data); }
    }

    private static CompletableFuture<byte[]> draw(ByteBuffer data,int count,int w,int h) {
        var device=RenderSystem.getDevice();
        var atlas=Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).getTextureView();
        TextureTarget target=new TextureTarget("Vitruvius inspection",w,h,GpuFormat.RGBA8_UNORM,null);
        CompletableFuture<byte[]> result=new CompletableFuture<>();
        try {
            var encoder=device.createCommandEncoder();
            var seq=RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
            var indices=seq.getBuffer(count*6);
            try (var vertices=device.createBuffer(()->"inspection faces",GpuBuffer.USAGE_VERTEX|GpuBuffer.USAGE_COPY_DST,data);
                 var matrix=new ProjectionMatrixBuffer("inspection")) {
                RenderSystem.backupProjectionMatrix();
                try {
                    Projection p=new Projection();
                    p.setupOrtho(1,100,w,h,true);
                    RenderSystem.setProjectionMatrix(matrix.getBuffer(p),ProjectionType.ORTHOGRAPHIC);
                    var transform=RenderSystem.getDynamicUniforms().writeTransform(new Matrix4f().setTranslation(0,0,-10));
                    var pipeline=RenderSystem.getCompiledPipeline(PIPELINE);
                    try (var pass=encoder.createRenderPass(()->"inspection",target.getColorTextureView(),
                            Optional.of(new Vector4f(.14f,.15f,.17f,1)))) {
                        pass.setPipeline(pipeline);
                        RenderSystem.bindDefaultUniforms(pass);
                        pass.setUniform("DynamicTransforms",transform);
                        pass.setUniform("Sampler0",atlas,RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
                        pass.setVertexBuffer(0,vertices.slice());
                        pass.setIndexBuffer(indices,seq.type());
                        pass.drawIndexed(count*6,1,0,0,0);
                    }
                    encoder.submit();
                } finally { RenderSystem.restoreProjectionMatrix(); }
            }
            Screenshot.takeScreenshot(target,image->{
                try (image) { result.complete(PreviewImage.png(image.getPixels(),w,h)); }
                catch (Throwable ex) { result.completeExceptionally(ex); }
                finally { Minecraft.getInstance().execute(target::destroyBuffers); }
            });
            return result;
        } catch (Throwable ex) {
            target.destroyBuffers();
            throw ex;
        }
    }
}
