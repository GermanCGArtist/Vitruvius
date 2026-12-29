package dev.vitruvius.editor.workbench;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.liskov.core.FileTypeRegistry;
import dev.liskov.net.LiskovSyncClient;
import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.io.AssemblyIo;
import dev.vitruvius.editor.io.ProjectLayout;
import dev.vitruvius.editor.sync.LiskovShare;
import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Set;

/** Library definitions and the immutable copies used by projects. */
public final class ProceduralAssets {
    private static final String DIRECTORY = "Vitruvius Assets";
    public static final String DEFINITION = "asset.lasm";
    public static final String PREVIEW = "preview.png";

    private record Download(String head, long retryAt) {}
    private static final Map<String, Download> DOWNLOADS = new HashMap<>();

    private ProceduralAssets() {}

    public record Version(UUID id, long revision, boolean server) {
        public String repository() { return DIRECTORY + "/" + id; }
    }

    public static Version version(AssemblyIo.Lasm assembly) {
        if (assembly == null || !assembly.extra.has("asset")) return null;
        try {
            var asset = assembly.extra.getAsJsonObject("asset");
            return new Version(UUID.fromString(asset.get("id").getAsString()), asset.get("revision").getAsLong(),
                    asset.get("server").getAsBoolean());
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static boolean supported(AssemblyGraph.Node node) {
        return switch (node.op) {
            case NUMBER_INPUT, VECTOR_INPUT, BLOCK_STATE_INPUT, CURVE_INPUT -> true;
            case GEOMETRY_INPUT -> Set.of("Custom_Portal","Custom_Pier","Custom_Road_Overlay").contains(node.name);
            default -> false;
        };
    }

    public static boolean exposed(AssemblyIo.Lasm assembly, String input) {
        if (version(assembly) == null) return true;
        var ports = assembly.extra.getAsJsonObject("asset").get("controls");
        if (ports == null || !ports.isJsonArray()) return false;
        for (var port : ports.getAsJsonArray()) if (port.isJsonPrimitive() && port.getAsString().equals(input)) return true;
        return false;
    }

    static Path root(EditorSession session, boolean server) {
        if (!server) return session.schematicsDir().resolve(DIRECTORY);
        var drive = LiskovShare.get().serverDrive();
        return drive == null ? null : drive.rootDir().resolve(DIRECTORY);
    }

    public static List<Path> list(EditorSession session, boolean server) throws IOException {
        Path root = root(session, server);
        if (root == null || !Files.isDirectory(root)) return List.of();
        try (var dirs = Files.list(root)) {
            return dirs.map(path -> path.resolve(DEFINITION)).filter(Files::isRegularFile).sorted().toList();
        }
    }

    public static void downloadServerAssets() {
        var client = LiskovSyncClient.get();
        var server = client.activeServerId();
        if (server == null || LiskovShare.get().serverDrive() == null) return;
        for (var folder : client.foldersOf(server)) {
            if (folder.entries == null) continue;
            for (var entry : folder.entries) {
                if (entry.relativePath != null && (entry.relativePath.matches(DIRECTORY + "/[0-9a-f-]{36}")
                        || entry.relativePath.toLowerCase(java.util.Locale.ROOT).endsWith(".lasm"))) {
                    requestDownload(client, server, entry, true);
                }
            }
        }
    }

    private static void requestDownload(LiskovSyncClient client, String server,
                                        dev.liskov.core.sync.SyncWire.RepoEntry entry, boolean force) {
        String key = server + "/" + entry.repoId;
        Download previous = DOWNLOADS.get(key);
        long now = System.nanoTime();
        if (!force && previous != null && java.util.Objects.equals(previous.head(), entry.headCommitId)
                && now < previous.retryAt()) return;
        DOWNLOADS.put(key, new Download(entry.headCommitId, now + 30_000_000_000L));
        client.setOpen(entry.repoId, true);
        client.requestDownload(entry);
    }

    private static dev.liskov.core.sync.SyncWire.RepoEntry serverEntry(LiskovSyncClient client, String relative) {
        String server = client.activeServerId();
        if (server == null) return null;
        for (var folder : client.foldersOf(server)) {
            if (folder.entries == null) continue;
            for (var entry : folder.entries) if (relative.equals(entry.relativePath)) return entry;
        }
        return null;
    }

    private record VersionCheck(long modified, java.util.concurrent.CompletableFuture<Version> result) {}
    private static final Map<Path,VersionCheck> versions = new HashMap<>();

    public static Path latest(EditorSession session, Version version) {
        Path root = root(session, version.server());
        if (root == null) return null;
        Path candidate = root.resolve(version.id().toString()).resolve(DEFINITION);
        long stamp = candidate.toFile().lastModified();
        var check = versions.get(candidate);
        if (check == null || check.modified != stamp) {
            check = new VersionCheck(stamp, java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                try { return version(AssemblyIo.read(candidate)); }
                catch (IOException | RuntimeException ignored) { return null; }
            }));
            versions.put(candidate,check);
        }
        if (!check.result.isDone()) return null;
        Version next = check.result.getNow(null);
        if (version.server()) {
            var client = LiskovSyncClient.get();
            var entry = serverEntry(client, version.repository());
            if (entry != null && (next == null || entry.updatedAtMs > next.revision()))
                requestDownload(client, client.activeServerId(), entry, false);
        }
        return next != null && next.id().equals(version.id()) && next.revision() > version.revision() ? candidate : null;
    }

    public static Path save(EditorSession session, AssemblyGraph graph, Path base, String name, UUID id,
                            List<String> controls, byte[] png, boolean captured, boolean server) throws IOException {
        Path root = root(session, server);
        if (root == null) throw new IOException("Connect to Liskov before saving to the server library");
        Path staging = Files.createTempDirectory("vitruvius-asset-");
        try {
            var assembly = new AssemblyIo.Lasm(name);
            assembly.graph = graph.copy();
            assembly.graph.validate();
            long revision = System.currentTimeMillis();
            Path previous = root.resolve(id.toString()).resolve(DEFINITION);
            if (Files.exists(previous)) {
                Version old = version(AssemblyIo.read(previous));
                if (old != null) revision = Math.max(revision, old.revision() + 1);
            }
            var meta = new JsonObject();
            meta.addProperty("id", id.toString());
            meta.addProperty("revision", revision);
            meta.addProperty("server", server);
            if (captured) meta.addProperty("captured", true);
            var ports = new JsonArray();
            controls.forEach(ports::add);
            meta.add("controls", ports);
            assembly.extra.add("asset", meta);
            packageSources(assembly.graph, base, staging, staging, new HashMap<>());
            AssemblyIo.write(assembly, staging.resolve(DEFINITION));
            byte[] normalizedPng = dev.vitruvius.editor.assets.ThumbnailPolicy.normalizeForWrite(png);
            Files.write(staging.resolve(PREVIEW), normalizedPng);
            if (server) {
                var player = Minecraft.getInstance().player;
                var client = LiskovSyncClient.get();
                String repository = new Version(id, revision, true).repository();
                var entry = serverEntry(client, repository);
                if (entry != null && entry.headCommitId != null) {
                    var remote = new dev.liskov.core.vcs.VcsCommit();
                    remote.commitId = entry.headCommitId;
                    remote.versionNum = entry.versionNum;
                    remote.authorName = entry.authorName;
                    remote.timestampMs = entry.updatedAtMs;
                    remote.tree = new java.util.LinkedHashMap<>(entry.tree);
                    var store = new dev.liskov.core.vcs.VcsStore(dev.liskov.core.LiskovFs.get().vcsRootDir());
                    store.acceptRemoteCommit(client.activeServerId(), entry.repoId, remote, true);
                }
                var commit = client.publishPath(null, staging, repository,
                        FileTypeRegistry.LASM.id(), player == null ? "" : player.getUUID().toString(),
                        player == null ? "Player" : player.getGameProfile().name(), "Save " + name, false);
                if (commit == null) throw new IOException("Liskov disconnected before the save");
            } else {
                copy(staging, root.resolve(id.toString()));
            }
            return previous;
        } finally {
            try (var files = Files.walk(staging)) {
                for (Path path : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    public static Path pin(Path definition, Path project) throws IOException {
        var assembly = AssemblyIo.read(definition);
        Version version = version(assembly);
        if (version == null) throw new IOException("This file is not a library asset");
        Path destination = ProjectLayout.filesDir(project).resolve("assets")
                .resolve(version.id().toString()).resolve(Long.toString(version.revision()));
        Path pinned = destination.resolve(DEFINITION);
        if (!Files.isRegularFile(pinned)) {
            Path source = definition.toRealPath().getParent();
            validateSources(assembly.graph, source, source, new java.util.HashSet<>());
            Files.createDirectories(destination);
            Path preview = source.resolve(PREVIEW);
            if (Files.isRegularFile(preview)) Files.copy(preview, destination.resolve(PREVIEW), StandardCopyOption.REPLACE_EXISTING);
            packageSources(assembly.graph, source, destination, destination, new HashMap<>());
            AssemblyIo.write(assembly, pinned);
        }
        return pinned;
    }

    private static void copy(Path source, Path destination) throws IOException {
        try (var paths = Files.walk(source)) {
            var files = new ArrayList<>(paths.filter(Files::isRegularFile).toList());
            // Publish the definition last, after its dependencies and thumbnail are present.
            files.sort(java.util.Comparator.comparing(path -> path.getFileName().toString().equals(DEFINITION)));
            for (Path file : files) {
                Path target = destination.resolve(source.relativize(file));
                Files.createDirectories(target.getParent());
                Path temporary = Files.createTempFile(target.getParent(), ".asset-", ".tmp");
                try {
                    Files.copy(file, temporary, StandardCopyOption.REPLACE_EXISTING);
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } finally {
                    Files.deleteIfExists(temporary);
                }
            }
        }
    }

    public static void validateSources(AssemblyIo.Lasm assembly, Path directory) throws IOException {
        if (version(assembly) != null) {
            Path root = directory.toRealPath();
            validateSources(assembly.graph, root, root, new java.util.HashSet<>());
        }
    }

    private static void validateSources(AssemblyGraph graph, Path directory, Path root,
                                        java.util.Set<Path> seen) throws IOException {
        if (graph == null) throw new IOException("Asset has no procedural graph");
        for (var node : graph.nodes) {
            if (node.assembly != null) validateSources(node.assembly, directory, root, seen);
            if (node.op != AssemblyGraph.Op.SOURCE || node.path.isBlank()) continue;
            Path source = directory.resolve(node.path).toRealPath();
            if (!source.startsWith(root)) throw new IOException("Asset source is outside its library bundle");
            if (source.getFileName().toString().endsWith(".lasm") && seen.add(source))
                validateSources(AssemblyIo.read(source).graph, source.getParent(), root, seen);
        }
    }

    private static void packageSources(AssemblyGraph graph, Path original, Path written, Path bundle,
                                       Map<Path, Path> copied) throws IOException {
        for (var node : graph.nodes) {
            if (node.assembly != null) packageSources(node.assembly, original, written, bundle, copied);
            if (node.op != AssemblyGraph.Op.SOURCE || node.path.isBlank()) continue;
            Path source = original.resolve(node.path).toRealPath();
            Path target = copied.get(source);
            if (target == null) {
                target = bundle.resolve("sources").resolve(UUID.randomUUID().toString()).resolve("source-" + source.getFileName());
                copied.put(source, target);
                if (source.getFileName().toString().endsWith(".lasm")) {
                    var linked = AssemblyIo.read(source);
                    if (linked.graph == null) throw new IOException("Select a procedural .lasm source: " + source);
                    packageSources(linked.graph, source.getParent(), target.getParent(), bundle, copied);
                    AssemblyIo.write(linked, target);
                } else {
                    Files.createDirectories(target.getParent());
                    Files.copy(source, target);
                }
            }
            node.path = written.relativize(target).toString().replace('\\', '/');
        }
    }
}
