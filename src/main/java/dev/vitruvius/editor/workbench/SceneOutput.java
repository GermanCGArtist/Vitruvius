package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Node;
import dev.vitruvius.editor.core.ExternalNode;
import dev.vitruvius.editor.core.Transform;
import dev.vitruvius.editor.core.ObjectNode;
import dev.vitruvius.editor.io.AssemblyIo;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/** A content-addressed placement cache; the assembly on disk contains only its graph. */
public final class SceneOutput {
    private SceneOutput() {}
    public static List<Node> parts(Path file,Path base,AssemblyIo.Lasm assembly) throws IOException {
        MessageDigest hash;
        try { hash=MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
        var sources=new WorkbenchFiles(file.getParent());
        var result=new GraphEvaluator(assembly.graph,sources).geometry(assembly.graph.output);
        hash.update(AssemblyGraph.JSON.toJson(assembly.graph).getBytes(StandardCharsets.UTF_8));
        for (Path dependency:sources.dependencies) {
            try (var in=new DigestInputStream(Files.newInputStream(dependency),hash)) { in.transferTo(OutputStream.nullOutputStream()); }
        }
        List<Node> parts=new ArrayList<>();
        if (!result.regions.isEmpty()) {
            var heavy=new ExternalNode(stableId(file,"regions"),assembly.name+" regions","heavymatica:heavymatic");
            var spec=new GraphEvaluator.Geometry();
            spec.regions.addAll(result.regions);
            heavy.data().addProperty("spec",WorkbenchFiles.regionsJson(spec,assembly.name));
            heavy.data().addProperty("cutaway","WIREFRAME");
            heavy.setTransform(Transform.IDENTITY.withPos(spec.bounds().min()));
            parts.add(heavy);
        }
        if (result.blocks.isEmpty()) return List.copyOf(parts);
        String key=HexFormat.of().formatHex(hash.digest());
        Path dir=file.getParent().resolve(".workbench"), artifact=dir.resolve(key+".litematic");
        if (!Files.isRegularFile(artifact)) {
            Files.createDirectories(dir);
            Path stage=Files.createTempDirectory(dir,"publish-");
            Path temp=stage.resolve(artifact.getFileName());
            try {
                WorkbenchFiles.bake(result,temp);
                try { Files.move(temp,artifact); } catch (FileAlreadyExistsException ignored) {}
            } finally { Files.deleteIfExists(temp); Files.deleteIfExists(stage); }
        }
        ObjectNode part=new ObjectNode(stableId(file,"blocks"),assembly.name);
        part.setFile(base.relativize(artifact).toString().replace('\\','/'));
        parts.add(part);
        return List.copyOf(parts);
    }
    private static UUID stableId(Path file,String kind) {
        return UUID.nameUUIDFromBytes((file.toAbsolutePath().normalize()+"#"+kind).getBytes(StandardCharsets.UTF_8));
    }
}
