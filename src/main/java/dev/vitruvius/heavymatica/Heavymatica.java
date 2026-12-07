package dev.vitruvius.heavymatica;

import dev.liskov.ui.host.LiskovUiHost;
import dev.vitruvius.VitruviusPaths;
import dev.vitruvius.heavymatica.export.LlmExport;
import dev.vitruvius.heavymatica.manhattan.ManhattanBridge;
import dev.vitruvius.heavymatica.place.PlacementStore;
import dev.vitruvius.heavymatica.render.HeavymaticRender;
import dev.vitruvius.heavymatica.ui.HeavymaticWindow;
import dev.vitruvius.heavymatica.ui.HeavymaticaUi;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Entrypoint for Vitruvius's built-in Heavymatica subsystem (area presets, terrain cutaway, Manhattan/LLM export). */
public final class Heavymatica {
    public static final String MOD_ID = "heavymatica";
    public static final Logger LOGGER = LoggerFactory.getLogger("vitruvius-heavymatica");

    private static volatile boolean initialized;

    private Heavymatica() {}

    public static void init() {
        if (initialized) return;
        initialized = true;
        VitruviusPaths.heavymaticaDir();
        PlacementStore.init();
        ManhattanBridge.init();
        LlmExport.init();
        HeavymaticRender.init();
        HeavymaticaUi.init();
        LiskovUiHost.register(HeavymaticWindow.get());
        LOGGER.info("Built-in Heavymatica subsystem initialized");
    }
}
