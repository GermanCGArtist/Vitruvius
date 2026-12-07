package dev.vitruvius.heavymatica.manhattan;

import dev.vitruvius.heavymatica.core.HeavymaticRegion;
import dev.vitruvius.heavymatica.place.HeavymaticPlacement;
import dev.vitruvius.heavymatica.ui.HeavymaticWindow;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/**
 * "Send to Manhattan" for one placement, with its confirm dialogs (many boxes, replacing a script's area) and
 * messages. Client thread only. Decisions live in {@link SendRunner}.
 */
public final class SendFlow {
    private SendFlow() {}

    private static final SendRunner.Ui UI = new SendRunner.Ui() {
        @Override
        public void chat(String message) {
            SendFlow.chat(message);
        }

        @Override
        public void confirm(String message, Runnable yes, Runnable no) {
            Minecraft mc = Minecraft.getInstance();
            // Run callbacks on mc.execute(...) so chained confirmations for multiple regions open cleanly after closing the modal.
            HeavymaticWindow.openConfirm("Send to Manhattan", message, () -> mc.execute(yes), () -> mc.execute(no));
        }
    };

    private static void chat(String message) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) mc.player.sendSystemMessage(Component.literal("[Heavymatica] " + message));
    }

    /** Starts sending; may open confirm screens and returns at once. */
    public static void send(HeavymaticPlacement placement) {
        if (!ManhattanBridge.available()) {
            chat("Manhattan is not installed.");
            return;
        }
        new SendRunner(placement.manhattanName(), SendRunner.plan(placement), ManhattanBridge::put, UI, placement::markSent).start();
    }

    /** Removes the placement's areas from Manhattan (only ones Heavymatica owns). */
    public static void unsend(HeavymaticPlacement placement) {
        if (!ManhattanBridge.available()) {
            chat("Manhattan is not installed.");
            return;
        }
        int removed = 0;
        int total = 0;
        for (HeavymaticRegion r : placement.spec().regions()) {
            total++;
            if (ManhattanBridge.remove(placement.manhattanAreaName(r))) removed++;
        }
        chat("Removed " + removed + " of " + total + " areas of " + placement.manhattanName()
                + " from Manhattan" + (removed < total ? " (the rest were missing, in use, or not owned by Heavymatica)." : "."));
        // All gone: back to "never sent". Some left (in use, or taken over by a script): keep it flagged.
        if (removed == total) placement.clearSent();
        else if (removed > 0 && placement.lastSentHash() != 0) placement.markOutOfSync();
    }
}
