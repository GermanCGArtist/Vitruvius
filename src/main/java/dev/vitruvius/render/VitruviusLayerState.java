package dev.vitruvius.render;

import dev.vitruvius.VitruviusPaths;
import dev.vitruvius.editor.ui.LayerView;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Standalone render-layer state ({@code ALL}, {@code SINGLE}, {@code RANGE}, {@code ABOVE}, {@code BELOW} on X/Y/Z),
 * persisted to {@code config/vitruvius/layers.properties}.
 */
public final class VitruviusLayerState {
    private static volatile VitruviusLayerState instance;

    private final Path file;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private volatile LayerView current;

    public VitruviusLayerState(Path file) {
        this.file = Objects.requireNonNull(file, "file");
        this.current = load(file);
    }

    public static VitruviusLayerState shared() {
        VitruviusLayerState s = instance;
        if (s != null) return s;
        synchronized (VitruviusLayerState.class) {
            if (instance == null) {
                Path path;
                try {
                    path = VitruviusPaths.configDir().resolve("layers.properties");
                } catch (Throwable t) {
                    path = Path.of("config", "vitruvius", "layers.properties");
                }
                instance = new VitruviusLayerState(path);
            }
            return instance;
        }
    }

    public LayerView read() {
        return current;
    }

    public synchronized void write(LayerView view) {
        Objects.requireNonNull(view, "view");
        if (view.equals(current)) return;
        current = view;
        save(file, view);
        for (Runnable r : listeners) {
            try {
                r.run();
            } catch (Throwable t) {
                System.out.println("[Vitruvius] layer listener failed: " + t);
            }
        }
    }

    public boolean shows(int x, int y, int z) {
        return current.contains(x, y, z);
    }

    public void addListener(Runnable listener) {
        if (listener != null) listeners.add(listener);
    }

    public void removeListener(Runnable listener) {
        listeners.remove(listener);
    }

    public synchronized void cycleMode() {
        cycleMode(1);
    }

    public synchronized void cycleMode(int delta) {
        LayerView now = current;
        LayerView.Mode[] modes = LayerView.Mode.values();
        int idx = Math.floorMod(now.mode().ordinal() + delta, modes.length);
        write(now.withMode(modes[idx]));
    }

    public synchronized void stepLayer(int delta) {
        if (delta == 0) return;
        LayerView now = current;
        LayerView stepped = now.stepped(delta);
        if (!stepped.equals(now)) {
            write(stepped);
        }
    }

    private static LayerView load(Path file) {
        LayerView def = LayerView.all();
        if (!Files.isRegularFile(file)) return def;
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            props.load(in);
        } catch (IOException e) {
            return def;
        }
        LayerView.Mode mode = parseMode(props.getProperty("mode"), def.mode());
        int axis = clamp(parseInt(props.getProperty("axis"), def.axis()), 0, 2);
        int single = parseInt(props.getProperty("single"), def.single());
        int above = parseInt(props.getProperty("above"), def.above());
        int below = parseInt(props.getProperty("below"), def.below());
        int min = parseInt(props.getProperty("min"), def.min());
        int max = parseInt(props.getProperty("max"), def.max());
        return new LayerView(mode, axis, single, above, below, min, max);
    }

    private static void save(Path file, LayerView view) {
        try {
            Path parent = file.getParent();
            if (parent != null) Files.createDirectories(parent);
            Properties props = new Properties();
            props.setProperty("mode", view.mode().name());
            props.setProperty("axis", Integer.toString(view.axis()));
            props.setProperty("single", Integer.toString(view.single()));
            props.setProperty("above", Integer.toString(view.above()));
            props.setProperty("below", Integer.toString(view.below()));
            props.setProperty("min", Integer.toString(view.min()));
            props.setProperty("max", Integer.toString(view.max()));
            try (OutputStream out = Files.newOutputStream(file)) {
                props.store(out, "Vitruvius standalone render layer state");
            }
        } catch (IOException e) {
            System.out.println("[Vitruvius] failed to save layers.properties: " + e);
        }
    }

    private static LayerView.Mode parseMode(String s, LayerView.Mode fallback) {
        if (s == null || s.isBlank()) return fallback;
        try {
            return LayerView.Mode.valueOf(s.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return fallback;
        }
    }

    private static int parseInt(String s, int fallback) {
        if (s == null || s.isBlank()) return fallback;
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
