package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.workbench.GraphEvaluator.Geometry;
import dev.vitruvius.editor.workbench.PythonNode.Result;
import java.util.ArrayDeque;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/** Independent script runs. Only the coordinator writes the combined geometry. */
record PythonTasks(int count, int workers) {
    private static final int CAP = Math.clamp(Runtime.getRuntime().availableProcessors() - 2, 1, 4);
    private static final ExecutorService POOL = Executors.newFixedThreadPool(CAP,
            Thread.ofPlatform().daemon().name("vitruvius-python-", 1).factory());
    private static final Pattern HEADER = Pattern.compile("#\\s*@parallel\\b(.*)");
    private static final Pattern OPTIONS = Pattern.compile("([1-9][0-9]{0,2})(?:\\s+workers=([1-4]))?");

    static PythonTasks parse(String code) {
        if (code == null) return null;
        int end = code.indexOf('\n');
        var header = HEADER.matcher((end < 0 ? code : code.substring(0,end)).strip());
        if (!header.matches()) return null;
        var options = OPTIONS.matcher(header.group(1).strip());
        if (!options.matches() || Integer.parseInt(options.group(1)) > 256)
            throw new IllegalArgumentException("Expected # @parallel 16 workers=4 (1..256 tasks, 1..4 workers)");
        int count = Integer.parseInt(options.group(1));
        int requested = options.group(2) == null ? CAP : Integer.parseInt(options.group(2));
        return new PythonTasks(count, Math.min(count, Math.min(CAP, requested)));
    }

    interface Task { Result execute(int index, BooleanSupplier stop); }

    Result run(Geometry input, BooleanSupplier cancelled, Task task) {
        AtomicBoolean stopped = new AtomicBoolean();
        BooleanSupplier stop = () -> stopped.get() || (cancelled != null && cancelled.getAsBoolean());
        check(stop);
        Geometry out = PythonNode.copy(input);
        StringBuilder log = new StringBuilder();
        // Keep only a sliding window of results, even if the first task is slow.
        var queue = new ArrayDeque<Future<Result>>();
        int submitted = 0;
        try {
            for (int i = 0; i < count; i++) {
                check(stop);
                while (submitted < count && queue.size() < workers) {
                    int index = submitted++;
                    queue.add(POOL.submit(() -> {
                        check(stop);
                        return task.execute(index,stop);
                    }));
                }
                Result result;
                try {
                    result = queue.getFirst().get();
                } catch (ExecutionException ex) {
                    if (ex.getCause() instanceof CancellationException c) throw c;
                    if (ex.getCause() instanceof Error error) throw error;
                    throw new IllegalArgumentException("Python task " + i + ": " + ex.getCause().getMessage(), ex.getCause());
                }
                queue.removeFirst();
                overlay(out,result.geometry(),stop);
                log.append(result.printed(),0,Math.min(20_000-log.length(),result.printed().length()));
            }
            check(stop);
            return new Result(out,log.toString());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Python evaluation interrupted");
        } finally {
            stopped.set(true);
            for (var pending : queue) pending.cancel(true);
        }
    }

    private static void check(BooleanSupplier stop) {
        if (stop.getAsBoolean()) throw new CancellationException("Evaluation cancelled");
    }

    private static void overlay(Geometry out, Geometry part, BooleanSupplier stop) {
        int visited = 0;
        if (out.regions.size() + part.regions.size() > GraphEvaluator.LIMIT)
            throw new IllegalArgumentException("Too many role boxes in combined Python output");
        out.regions.addAll(part.regions);
        out.notes.addAll(part.notes,Placement.IDENTITY);
        for (var entry : part.blocks.entrySet()) {
            if ((visited++ & 4095) == 0) check(stop);
            if (out.blocks.size() >= GraphEvaluator.LIMIT && !out.blocks.containsKey(entry.getKey()))
                throw new IllegalArgumentException("Combined Python output exceeds " + GraphEvaluator.LIMIT + " blocks");
            out.put(entry.getKey(),entry.getValue());
        }
        for (var group : part.groups.entrySet()) {
            for (var p : group.getValue()) {
                if ((visited++ & 4095) == 0) check(stop);
                if (part.blocks.containsKey(p)) out.group(group.getKey(),p);
            }
        }
    }
}
