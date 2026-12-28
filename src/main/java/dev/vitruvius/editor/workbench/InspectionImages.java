package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.*;
import dev.vitruvius.editor.workbench.GraphEvaluator.Geometry;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.*;
import java.util.*;
import javax.imageio.ImageIO;

final class InspectionImages {
    record Painted(Map<Vec3i,Integer> colors,String legend) {}

    static Painted colors(Inspection state,Geometry crop,Box clip,String mode) {
        Map<Vec3i,Integer> colors=new HashMap<>();
        Geometry g=state.current;
        StringBuilder legend=new StringBuilder();
        crop.blocks.forEach((p,c)->colors.put(p,mode.equals("material")?PreviewImage.color(c.state()):0x555c69));
        switch (mode) {
            case "material" -> {}
            case "overlaps" -> {
                Collection<Vec3i> hits=g.collisions==null?g.overlapPositions:g.collisions.keySet();
                for (Vec3i p:hits) colors.replace(p,0xff00cc);
                legend.append(" magenta=overlap");
            }
            case "groups" -> {
                int i=0;
                for (var entry:g.groups.entrySet()) {
                    int rgb=Color.HSBtoRGB((float)((i++*.618034)%1),.7f,1)&0xffffff;
                    boolean seen=false;
                    for (Vec3i p:entry.getValue()) if (colors.replace(p,rgb)!=null) seen=true;
                    if (seen && legend.length()<320) legend.append(" ").append(entry.getKey()).append("=#").append("%06x".formatted(rgb));
                }
            }
            case "diff" -> {
                if (state.previous==null) throw new IllegalStateException("No prior evaluation");
                crop.blocks.forEach((p,c)->{
                    var old=state.previous.blocks.get(p);
                    if (old==null) colors.put(p,0x44ff66);
                    else if (!old.equals(c)) colors.put(p,0xffb020);
                });
                for (Vec3i p:state.previous.blocks.keySet())
                    if ((clip==null || clip.contains(p)) && !g.blocks.containsKey(p)) colors.put(p,0xff3344);
                legend.append(" green=added amber=changed red=removed");
            }
            default -> throw new IllegalArgumentException("Unknown color mode");
        }
        return new Painted(colors,legend.toString());
    }

    static byte[] sheet(List<byte[]> images,List<String> labels,int size) throws IOException {
        if (images.size()==1) return images.getFirst();
        BufferedImage out=new BufferedImage(size*2,size*(images.size()==2?1:2),BufferedImage.TYPE_INT_RGB);
        var graphics=out.createGraphics();
        try {
            for (int i=0;i<images.size();i++) {
                int x=(i%2)*size,y=(i/2)*size;
                BufferedImage img=ImageIO.read(new ByteArrayInputStream(images.get(i)));
                graphics.drawImage(img,x+(size-img.getWidth())/2,y+(size-img.getHeight())/2,null);
                graphics.setColor(Color.BLACK);
                graphics.fillRect(x,y,size,15);
                graphics.setColor(Color.WHITE);
                graphics.drawString(labels.get(i),x+3,y+12);
            }
        } finally { graphics.dispose(); }
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        ImageIO.write(out,"png",bytes);
        return bytes.toByteArray();
    }
}
