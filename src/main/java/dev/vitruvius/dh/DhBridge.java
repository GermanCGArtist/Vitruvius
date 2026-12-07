package dev.vitruvius.dh;

import net.fabricmc.loader.api.FabricLoader;

/**
 * Optional Distant Horizons integration entrypoint.
 * Never references {@code com.seibel.distanthorizons.*} unless {@code distanthorizons} is loaded.
 */
public final class DhBridge {
    private static volatile boolean initialized;

    private DhBridge() {}

    public static void init() {
        if (initialized) return;
        initialized = true;
        if (!FabricLoader.getInstance().isModLoaded("distanthorizons")) {
            return;
        }
        try {
            DhSceneSync.init();
        } catch (Throwable t) {
            System.out.println("[Vitruvius] Distant Horizons integration failed to initialize: " + t);
        }
    }
}
