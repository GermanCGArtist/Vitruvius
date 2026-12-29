package dev.vitruvius.heavymatica.place;

import dev.vitruvius.VitruviusPaths;
import dev.vitruvius.api.SceneGraphApi;
import dev.vitruvius.heavymatica.Heavymatica;
import dev.vitruvius.heavymatica.core.HeavymaticJson;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** The placements of the current world; saved to Liskov's local/heavymatica/placements/&lt;WorldKey&gt;.json. Client thread only. */
public final class PlacementStore {
    private static final int SAVE_DELAY_TICKS = 20;

    private static final List<HeavymaticPlacement> PLACEMENTS = new ArrayList<>();
    private static final Map<UUID, HeavymaticPlacement> BY_ID = new HashMap<>();
    private static final Map<String, HeavymaticPlacement> BY_ENTRY_ID = new HashMap<>();
    private static final List<Runnable> LISTENERS = new ArrayList<>();
    private static String worldKey;
    private static boolean dirty;
    private static int ticksSinceChange;

    private PlacementStore() {
    }

    public static void init() {
        HeavymaticPlacement.changeHook = p -> changed();
        SceneGraphApi.setHeavymaticPlacementResolver(id -> byId(id)
                .map(p -> new SceneGraphApi.PlacementSpecData(
                        HeavymaticJson.write(p.spec()),
                        p.enabled(),
                        p.regionVisible()))
                .orElse(null));
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> client.execute(PlacementStore::onJoin));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> onLeave());
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (dirty && ++ticksSinceChange >= SAVE_DELAY_TICKS) saveNow();
        });
    }

    /** Whether the placements of a world are loaded. */
    public static boolean ready() {
        return worldKey != null;
    }

    private static HeavymaticPlacement preview;

    /** An unsaved placement that is only drawn (the live preview of Vitruvius's Shape generator); null removes it. */
    public static void setPreview(HeavymaticPlacement p) {
        if (preview == null && p == null) return;
        preview = p;
        fire();      // redraw; no save
    }

    // Runtime links never enter the save file or the proxy-to-editor import loop.
    private static List<HeavymaticPlacement> linked = List.of();

    public static List<HeavymaticPlacement> linked() { return linked; }

    public static void setLinked(List<HeavymaticPlacement> next) {
        if (linked.equals(next)) return;
        linked = List.copyOf(next);
        fire();
    }

    /** Everything that is drawn: the placements and the preview. */
    public static List<HeavymaticPlacement> renderables() {
        if (preview == null && linked.isEmpty()) return all();
        List<HeavymaticPlacement> out = new ArrayList<>(PLACEMENTS);
        out.addAll(linked);
        if (preview != null) out.add(preview);
        return out;
    }

    public static List<HeavymaticPlacement> all() {
        return List.copyOf(PLACEMENTS);
    }

    public static Optional<HeavymaticPlacement> byId(UUID id) {
        return Optional.ofNullable(id == null ? null : BY_ID.get(id));
    }

    public static Optional<HeavymaticPlacement> byEntryId(String entryId) {
        return Optional.ofNullable(entryId == null ? null : BY_ENTRY_ID.get(entryId));
    }

    public static void add(HeavymaticPlacement p) {
        PLACEMENTS.add(p);
        BY_ID.put(p.id(), p);
        BY_ENTRY_ID.put(p.entryId(), p);
        changed();
    }

    public static void remove(HeavymaticPlacement p) {
        if (PLACEMENTS.remove(p)) {
            BY_ID.remove(p.id());
            BY_ENTRY_ID.remove(p.entryId());
            changed();
        }
    }

    private static void rebuildIndex() {
        BY_ID.clear();
        BY_ENTRY_ID.clear();
        for (HeavymaticPlacement p : PLACEMENTS) {
            BY_ID.put(p.id(), p);
            BY_ENTRY_ID.put(p.entryId(), p);
        }
    }

    public static void addListener(Runnable r) {
        LISTENERS.add(r);
    }

    private static void changed() {
        if (worldKey != null) {
            dirty = true;
            ticksSinceChange = 0;
        }
        fire();
    }

    private static void fire() {
        for (Runnable r : List.copyOf(LISTENERS)) {
            try {
                r.run();
            } catch (RuntimeException e) {
                Heavymatica.LOGGER.warn("Placement listener failed", e);
            }
        }
    }

    /** The current world's placements in the standalone Heavymatica's config file, read on first use per join. */
    private static java.util.Map<UUID, HeavymaticPlacement> legacy;

    /**
     * Brings back a placement that the standalone Heavymatica saved in {@code config/heavymatica/placements} and the
     * one-time copy into Liskov missed (it skips a world whose file already existed there). Editor objects in projects
     * still point at those placements; without them the sync used to delete the objects.
     */
    public static Optional<HeavymaticPlacement> importLegacy(UUID id) {
        if (worldKey == null || id == null) return Optional.empty();
        if (legacy == null) {
            legacy = new java.util.HashMap<>();
            Path f = VitruviusPaths.legacyHeavymaticaDir().resolve("placements").resolve(worldKey + ".json");
            if (Files.isRegularFile(f)) {
                try {
                    for (HeavymaticPlacement p : PlacementJson.read(Files.readString(f, StandardCharsets.UTF_8))) legacy.put(p.id(), p);
                } catch (Exception e) {
                    Heavymatica.LOGGER.warn("Cannot read the old placements file {}: {}", f, e.toString());
                }
            }
        }
        HeavymaticPlacement p = legacy.remove(id);
        if (p == null || byId(id).isPresent()) return byId(id);
        Heavymatica.LOGGER.info("Recovered heavymatic placement {} ({}) from config/heavymatica", id, p.presetName());
        add(p);
        return Optional.of(p);
    }

    private static Path fileFor(String key) {
        return VitruviusPaths.heavymaticaDir().resolve("placements").resolve(key + ".json");
    }

    private static void onJoin() {
        if (worldKey != null) onLeave();
        String key = WorldKey.current();
        PLACEMENTS.clear();
        BY_ID.clear();
        BY_ENTRY_ID.clear();
        legacy = null;
        dirty = false;
        worldKey = key;
        if (key != null) {
            Path f = fileFor(key);
            if (Files.isRegularFile(f)) {
                try {
                    PLACEMENTS.addAll(PlacementJson.read(Files.readString(f, StandardCharsets.UTF_8)));
                    rebuildIndex();
                } catch (Exception e) {
                    Heavymatica.LOGGER.error("Unreadable placements file {}, starting empty", f, e);
                    PLACEMENTS.clear();
                    BY_ID.clear();
                    BY_ENTRY_ID.clear();
                    try {
                        Files.move(f, f.resolveSibling(f.getFileName() + ".broken-" + System.currentTimeMillis()),
                                StandardCopyOption.REPLACE_EXISTING);
                    } catch (IOException io) {
                        Heavymatica.LOGGER.warn("Could not rename broken file", io);
                    }
                }
            }
        }
        fire();
    }

    private static void onLeave() {
        if (dirty) saveNow();
        PLACEMENTS.clear();
        BY_ID.clear();
        BY_ENTRY_ID.clear();
        linked = List.of();
        preview = null;
        legacy = null;
        worldKey = null;
        dirty = false;
        dev.vitruvius.heavymatica.ui.ProxySync.reset();
        fire();
    }

    private static void saveNow() {
        dirty = false;
        if (worldKey == null) return;
        Path f = fileFor(worldKey);
        try {
            Files.createDirectories(f.getParent());
            Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
            Files.writeString(tmp, PlacementJson.write(PLACEMENTS), StandardCharsets.UTF_8);
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            Heavymatica.LOGGER.error("Cannot save placements to {}", f, e);
        }
    }
}
