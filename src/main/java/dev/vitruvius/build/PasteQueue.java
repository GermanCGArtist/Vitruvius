package dev.vitruvius.build;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;

/** Paste commands waiting to be sent, tied to the level they were made for: they are never sent into another one. */
final class PasteQueue {
    private final Deque<String> commands = new ArrayDeque<>();
    private Object level;

    /** Replaces what is waiting. */
    void start(Object level, Collection<String> next) {
        commands.clear();
        commands.addAll(next);
        this.level = level;
    }

    boolean isEmpty() {
        return commands.isEmpty();
    }

    /** Drops everything when {@code current} (null when not in a world) is not the paste's level; how many were dropped. */
    int dropUnless(Object current) {
        if (commands.isEmpty() || current == level) return 0;
        int dropped = commands.size();
        clear();
        return dropped;
    }

    /** The next command, or null. */
    String poll() {
        String c = commands.pollFirst();
        if (commands.isEmpty()) level = null;
        return c;
    }

    void clear() {
        commands.clear();
        level = null;
    }
}
