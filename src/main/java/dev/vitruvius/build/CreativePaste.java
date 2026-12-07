package dev.vitruvius.build;

import dev.vitruvius.render.VitruviusLayerState;
import dev.vitruvius.render.VitruviusWorldRenderer;
import dev.vitruvius.scene.LiveScene;
import dev.vitruvius.shape.mc.BlockParsing;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Creative-mode paste of the active {@link LiveScene} (respecting live modifiers and {@link VitruviusLayerState}).
 * Uses direct {@link ServerLevel#setBlock} in singleplayer or batched {@code /setblock} commands in multiplayer.
 */
public final class CreativePaste {
    private static final int COMMANDS_PER_TICK = 64;
    private static final Deque<String> COMMAND_QUEUE = new ArrayDeque<>();
    private static volatile boolean initialized;

    private CreativePaste() {}

    public static void init() {
        if (initialized) return;
        initialized = true;

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (COMMAND_QUEUE.isEmpty() || mc.player == null || mc.player.connection == null) return;
            int sent = 0;
            while (sent < COMMANDS_PER_TICK && !COMMAND_QUEUE.isEmpty()) {
                mc.player.connection.sendCommand(COMMAND_QUEUE.pollFirst());
                sent++;
            }
            if (COMMAND_QUEUE.isEmpty()) {
                mc.player.sendOverlayMessage(Component.literal("[Vitruvius] Creative Paste complete."));
                VitruviusWorldRenderer.invalidateAll();
            }
        });
    }

    public static int pasteAll() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return 0;
        if (!mc.player.isCreative()) {
            mc.player.sendOverlayMessage(Component.literal("[Vitruvius] Creative Paste requires Creative mode."));
            return 0;
        }

        LiveScene scene = LiveScene.shared();
        VitruviusLayerState layers = VitruviusLayerState.shared();

        record Entry(BlockPos pos, BlockState state, String rawState) {}
        List<Entry> entries = new ArrayList<>();

        for (long key : scene.populatedSections()) {
            int sx = SectionPos.x(key);
            int sy = SectionPos.y(key);
            int sz = SectionPos.z(key);
            scene.forEachBlockInSection(sx, sy, sz, (wx, wy, wz, stateStr) -> {
                if (!layers.shows(wx, wy, wz)) return;
                BlockState state = BlockParsing.parse(stateStr);
                if (state == null || state.isAir()) return;
                entries.add(new Entry(new BlockPos(wx, wy, wz), state, stateStr));
            });
        }

        if (entries.isEmpty()) {
            mc.player.sendOverlayMessage(Component.literal("[Vitruvius] Nothing to paste."));
            return 0;
        }

        MinecraftServer server = mc.getSingleplayerServer();
        if (server != null) {
            var dimKey = mc.level.dimension();
            server.execute(() -> {
                ServerLevel serverLevel = server.getLevel(dimKey);
                if (serverLevel == null) return;
                for (Entry e : entries) {
                    serverLevel.setBlock(e.pos(), e.state(), 3);
                }
            });
            mc.player.sendOverlayMessage(
                    Component.literal("[Vitruvius] Pasted " + entries.size() + " blocks.")
            );
            VitruviusWorldRenderer.invalidateAll();
            return entries.size();
        }

        COMMAND_QUEUE.clear();
        for (Entry e : entries) {
            BlockPos p = e.pos();
            COMMAND_QUEUE.addLast("setblock " + p.getX() + " " + p.getY() + " " + p.getZ() + " " + e.rawState());
        }
        mc.player.sendOverlayMessage(
                Component.literal("[Vitruvius] Pasting " + entries.size() + " blocks via /setblock...")
        );
        return entries.size();
    }
}
