package dev.vitruvius.editor.mc;

import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.core.AssemblyNode;
import dev.vitruvius.editor.core.BakeParts;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.ui.ToastQueue;
import dev.vitruvius.scene.BlockStateTransform;
import dev.vitruvius.schematic.BlockPaletteGrid;
import dev.vitruvius.schematic.SchematicCache;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;

import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Copies the current assembly output into an integrated world without modifying the project instance. */
public final class AssetWorldCopy {
    private static final int MAX_BLOCKS = 65_536;
    private static final long MAX_CELLS = 16_000_000;

    private record Cell(String state, CompoundTag data) {}

    public record DiffSummary(int total, int added, int replaced, int unchanged, int outOfBounds, String error) {}

    private AssetWorldCopy() {}

    /** Computes a dry-run diff comparing the assembly output against the current client world. */
    public static DiffSummary preview(EditorSession session, AssemblyNode assembly) {
        String blocked = session.linkExportBlockReason(assembly);
        if (blocked != null) return new DiffSummary(0, 0, 0, 0, 0, blocked);
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.level == null) return new DiffSummary(0, 0, 0, 0, 0, "No world loaded");
        try {
            var parent = session.scene().worldTransform(assembly.parent());
            var parts = BakeParts.collect(List.of(assembly), parent, null, session.boundsEnv());
            Map<BlockPos, Cell> cells = collect(session, parts);
            if (cells.isEmpty()) return new DiffSummary(0, 0, 0, 0, 0, "No visible blocks to copy");
            int added = 0, replaced = 0, unchanged = 0, oob = 0;
            Map<String, BlockState> states = new HashMap<>();
            var lookup = client.level.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.BLOCK);
            for (var entry : cells.entrySet()) {
                var pos = entry.getKey();
                if (!client.level.isInWorldBounds(pos) || !client.level.getWorldBorder().isWithinBounds(pos) || !client.level.hasChunkAt(pos)) {
                    oob++;
                    continue;
                }
                String stateKey = entry.getValue().state();
                BlockState expected;
                if (states.containsKey(stateKey)) {
                    expected = states.get(stateKey);
                } else {
                    try { expected = net.minecraft.commands.arguments.blocks.BlockStateParser.parseForBlock(lookup, stateKey, false).blockState(); }
                    catch (Exception e) { expected = null; }
                    states.put(stateKey, expected);
                }
                BlockState actual = client.level.getBlockState(pos);
                if (expected != null && actual.equals(expected)) unchanged++;
                else if (actual.isAir()) added++;
                else replaced++;
            }
            return new DiffSummary(cells.size(), added, replaced, unchanged, oob, null);
        } catch (IOException | RuntimeException e) {
            return new DiffSummary(0, 0, 0, 0, 0, e.getMessage());
        }
    }

    public static void commit(EditorSession session, AssemblyNode assembly) {
        String blocked = session.linkExportBlockReason(assembly);
        if (blocked != null) {
            session.toast(ToastQueue.Level.ERROR, "Cannot copy asset into the world: " + blocked);
            return;
        }
        Minecraft client = Minecraft.getInstance();
        var server = client.getSingleplayerServer();
        if (server == null || client.player == null || client.level == null) return;
        var dimension = client.level.dimension();
        var playerId = client.player.getUUID();
        try {
            var parent = session.scene().worldTransform(assembly.parent());
            var parts = BakeParts.collect(List.of(assembly), parent, null, session.boundsEnv());
            Map<BlockPos, Cell> cells = collect(session, parts);
            if (cells.isEmpty()) throw new IOException("The asset has no visible blocks to copy");
            server.execute(() -> {
                var player = server.getPlayerList().getPlayer(playerId);
                var level = server.getLevel(dimension);
                if (level == null || player == null || player.level() != level
                        || !player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)) {
                    notify(client, session, ToastQueue.Level.WARN, "World copy requires permission to run build commands");
                    return;
                }
                Map<String, BlockState> states = new HashMap<>();
                try {
                    for (var entry : cells.entrySet()) {
                        var pos = entry.getKey();
                        if (!level.isInWorldBounds(pos) || !level.getWorldBorder().isWithinBounds(pos) || !level.hasChunkAt(pos))
                            throw new IOException("Every output block must be within loaded world bounds");
                        String state = entry.getValue().state();
                        if (!states.containsKey(state)) {
                            states.put(state, net.minecraft.commands.arguments.blocks.BlockStateParser
                                    .parseForBlock(level.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.BLOCK),
                                            state, false).blockState());
                        }
                    }
                    for (var entry : cells.entrySet()) {
                        var pos = entry.getKey();
                        Cell cell = entry.getValue();
                        level.setBlock(pos, states.get(cell.state()), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS);
                        var entity = level.getBlockEntity(pos);
                        if (cell.data() != null && entity != null) {
                            var tag = cell.data().copy();
                            tag.putInt("x", pos.getX());
                            tag.putInt("y", pos.getY());
                            tag.putInt("z", pos.getZ());
                            entity.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), tag));
                            entity.setChanged();
                            level.sendBlockUpdated(pos, entity.getBlockState(), entity.getBlockState(), Block.UPDATE_CLIENTS);
                        }
                    }
                    notify(client, session, ToastQueue.Level.INFO, "Copied " + cells.size() + " asset blocks into the world");
                } catch (Exception e) {
                    notify(client, session, ToastQueue.Level.ERROR, "World copy failed: " + e.getMessage());
                }
            });
        } catch (IOException | RuntimeException e) {
            session.toast(ToastQueue.Level.ERROR, "Cannot copy asset into the world: " + e.getMessage());
        }
    }

    private static Map<BlockPos, Cell> collect(EditorSession session, List<BakeParts.Part> parts) throws IOException {
        Map<BlockPos, Cell> output = new LinkedHashMap<>();
        long scanned = 0;
        for (var part : parts) {
            var path = session.fileOf(part.object(), part.base());
            var schematic = path == null ? null : SchematicCache.shared().getOrNull(path);
            if (schematic == null) throw new IOException("An asset output file is unavailable");
            var transform = part.world();
            for (var region : schematic.regions().values()) {
                scanned += (long) region.sizeX() * region.sizeY() * region.sizeZ();
                if (scanned > MAX_CELLS) throw new IOException("The asset bounds are too large for a direct world copy");
                Map<Vec3i, CompoundTag> tags = new HashMap<>();
                for (var tag : region.blockEntities()) {
                    tags.put(new Vec3i(tag.getIntOr("x", 0), tag.getIntOr("y", 0), tag.getIntOr("z", 0)), tag);
                }
                for (int y = 0; y < region.sizeY(); y++) {
                    for (int z = 0; z < region.sizeZ(); z++) {
                        for (int x = 0; x < region.sizeX(); x++) {
                            String state = region.blockAt(x, y, z);
                            if (BlockPaletteGrid.isAir(state)) continue;
                            var pos = transform.apply(new Vec3i(region.posX() + x, region.posY() + y, region.posZ() + z));
                            output.put(new BlockPos(pos.x(), pos.y(), pos.z()), new Cell(
                                    BlockStateTransform.transform(state, transform.rot(), transform.mirror()),
                                    tags.get(new Vec3i(x, y, z))));
                            if (output.size() > MAX_BLOCKS) throw new IOException("Direct world copies support up to " + MAX_BLOCKS + " blocks");
                        }
                    }
                }
            }
        }
        return output;
    }

    private static void notify(Minecraft client, EditorSession session, ToastQueue.Level level, String message) {
        client.execute(() -> session.toast(level, message));
    }
}
