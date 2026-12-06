package dev.vitruvius;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import dev.vitruvius.editor.core.Rot;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import org.lwjgl.glfw.GLFW;


/**
 * The only place that touches Minecraft APIs which differ between versions (current screen, mouse button state,
 * block registry and block state parsing, the local player).
 */
public final class Compat {
    private Compat() {}

    public static Rotation blockRotation(Rot rot) {
        return switch (rot) {
            case NONE -> Rotation.NONE;
            case CW_90 -> Rotation.CLOCKWISE_90;
            case CW_180 -> Rotation.CLOCKWISE_180;
            case CCW_90 -> Rotation.COUNTERCLOCKWISE_90;
        };
    }

    /** The screen that is open right now, or null. */
    public static Screen screen() {
        return Minecraft.getInstance().gui.screen();
    }

    /**
     * Whether the left mouse button is held right now. Asks the UI host (which sees every mouse event): Minecraft's MouseHandler.isLeftPressed is not
     * updated while a screen handles the click, so it stays false inside menus.
     */
    public static boolean leftDown() {
        return dev.liskov.ui.host.LiskovUiHost.isMouseDown(GLFW.GLFW_MOUSE_BUTTON_LEFT);
    }

    /**
     * Parses "oak_log[axis=x]" (namespace optional) against the block registry. Throws a CommandSyntaxException with
     * a readable raw message when it is not a block state; tags, NBT and trailing text are refused.
     */
    public static BlockState parseBlockState(String text) throws CommandSyntaxException {
        StringReader reader = new StringReader(text);
        BlockState state = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, reader, false).blockState();
        if (reader.canRead()) throw new SimpleCommandExceptionType(() -> "Unexpected text after the block state").createWithContext(reader);
        return state;
    }

    /** The id of the block in the local player's main hand, or null (empty hand, not a block item, no player). */
    public static String mainHandBlockId() {
        var player = Minecraft.getInstance().player;
        if (player == null || !(player.getMainHandItem().getItem() instanceof BlockItem item)) return null;
        return BuiltInRegistries.BLOCK.getKey(item.getBlock()).toString();
    }

    /** The local player's block position, or null when there is no player. */
    public static BlockPos playerBlockPos() {
        var player = Minecraft.getInstance().player;
        return player == null ? null : player.blockPosition();
    }

    /** The local player's name, or "Shape Generator" when there is no player. */
    public static String playerName() {
        var player = Minecraft.getInstance().player;
        return player == null ? "Shape Generator" : player.getGameProfile().name();
    }
}
