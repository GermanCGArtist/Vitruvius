package dev.vitruvius.heavymatica.export;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * FIFO export queue and memory-safe streaming output for Heavymatica exports.
 * Client thread only.
 */
public final class ExportQueue {
    /** Cap clipboard copies safely below LWJGL's 64 KB MemoryStack used by SDL_SetClipboardText (UTF-8 can be up to 4 bytes/char). */
    public static final int MAX_CLIPBOARD_CHARS = 32_000;

    /** Live progress of the currently running export, for the HUD progress bar. */
    public record Progress(String label, int done, int total, float fraction, int queued) {}

    public static Progress activeProgress() {
        Progress p = FolderExport.progress();
        return p != null ? p : LlmExport.progress();
    }

    private record Entry(String label, Runnable start) {}

    private static final Deque<Entry> QUEUE = new ArrayDeque<>();
    private static Entry active;

    private ExportQueue() {}

    public static void enqueue(String label, Runnable start) {
        if (active == null) {
            active = new Entry(label, start);
            start.run();
        } else {
            QUEUE.addLast(new Entry(label, start));
            chat("Queued export: " + label + " (" + QUEUE.size() + " in queue)");
        }
    }

    public static void finishCurrent() {
        active = null;
        Entry next = QUEUE.pollFirst();
        if (next != null) {
            active = next;
            chat("Starting queued export: " + next.label + "...");
            next.start.run();
        }
    }

    public static boolean isRunning() {
        return active != null;
    }

    public static int pendingCount() {
        return QUEUE.size();
    }

    public static void clear() {
        QUEUE.clear();
        active = null;
    }

    public static void chat(String msg) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) mc.player.sendSystemMessage(Component.literal(msg));
    }

    /** Copies text to the clipboard without ever crashing on LWJGL MemoryStack overflow. */
    public static boolean trySetClipboard(String text) {
        if (text == null || text.length() > MAX_CLIPBOARD_CHARS) return false;
        try {
            Minecraft.getInstance().keyboardHandler.setClipboard(text);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Streams export text directly to a UTF-8 file, counting lines on the fly and buffering at most
     * {@link #MAX_CLIPBOARD_CHARS} for the clipboard so large exports never OOM.
     */
    public static final class StreamingSink implements Appendable, AutoCloseable {
        private final BufferedWriter writer;
        private StringBuilder clip;
        private boolean clipboardTooLarge;
        private long lines;
        private boolean lastWasNewline;
        private boolean anyChar;

        public StreamingSink(Path file) throws IOException {
            this(file, true);
        }

        public StreamingSink(Path file, boolean allowClipboard) throws IOException {
            Files.createDirectories(file.getParent());
            this.writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8);
            this.clipboardTooLarge = !allowClipboard;
            this.clip = allowClipboard ? new StringBuilder() : null;
        }

        @Override
        public Appendable append(CharSequence csq) throws IOException {
            return append(csq, 0, csq.length());
        }

        @Override
        public Appendable append(CharSequence csq, int start, int end) throws IOException {
            writer.append(csq, start, end);
            for (int i = start; i < end; i++) {
                char c = csq.charAt(i);
                anyChar = true;
                lastWasNewline = (c == '\n');
                if (lastWasNewline) lines++;
            }
            if (!clipboardTooLarge) {
                int len = end - start;
                if (clip.length() + len > MAX_CLIPBOARD_CHARS) {
                    clipboardTooLarge = true;
                    clip = null;
                } else {
                    clip.append(csq, start, end);
                }
            }
            return this;
        }

        @Override
        public Appendable append(char c) throws IOException {
            writer.append(c);
            anyChar = true;
            lastWasNewline = (c == '\n');
            if (lastWasNewline) lines++;
            if (!clipboardTooLarge) {
                if (clip.length() + 1 > MAX_CLIPBOARD_CHARS) {
                    clipboardTooLarge = true;
                    clip = null;
                } else {
                    clip.append(c);
                }
            }
            return this;
        }

        public long lineCount() {
            if (!anyChar) return 0;
            return lastWasNewline ? lines : lines + 1;
        }

        public boolean copiedToClipboard() {
            return !clipboardTooLarge && clip != null;
        }

        public String clipboardText() {
            return clip == null ? null : clip.toString();
        }

        @Override
        public void close() throws IOException {
            writer.close();
        }
    }
}
