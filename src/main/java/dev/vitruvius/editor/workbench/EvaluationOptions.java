package dev.vitruvius.editor.workbench;

import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * Shared immutable options for procedural graph evaluation and scene output generation.
 * Supports monotonic generation IDs, cooperative cancellation, bounded immutable caching,
 * lightweight non-exportable draft previews, zero-disk in-memory previews, component fingerprint
 * reuse, and telemetry collection.
 */
public record EvaluationOptions(
        long generation,
        BooleanSupplier cancelled,
        EvaluationCache cache,
        boolean draft,
        boolean writeDisk,
        Map<String, String> previousFingerprints,
        EvaluationTelemetry telemetry,
        int instanceWorldY
) {
    private static final BooleanSupplier NEVER = () -> false;
    private static final EvaluationOptions DEFAULTS =
            new EvaluationOptions(0L, NEVER, null, false, true, Map.of(), null, 0);

    public EvaluationOptions(
            long generation,
            BooleanSupplier cancelled,
            EvaluationCache cache,
            boolean draft,
            boolean writeDisk,
            Map<String, String> previousFingerprints,
            EvaluationTelemetry telemetry
    ) {
        this(generation, cancelled, cache, draft, writeDisk, previousFingerprints, telemetry, 0);
    }

    public EvaluationOptions {
        cancelled = cancelled == null ? NEVER : cancelled;
        previousFingerprints = previousFingerprints == null || previousFingerprints.isEmpty()
                ? Map.of()
                : Map.copyOf(previousFingerprints);
    }

    public static EvaluationOptions defaults() {
        return DEFAULTS;
    }

    public static EvaluationOptions preview(
            long generation,
            BooleanSupplier cancelled,
            EvaluationCache cache,
            boolean draft,
            boolean writeDisk,
            Map<String, String> previousFingerprints,
            EvaluationTelemetry telemetry
    ) {
        return new EvaluationOptions(generation, cancelled, cache, draft, writeDisk, previousFingerprints, telemetry, 0);
    }

    public boolean isCancelled() {
        return cancelled.getAsBoolean();
    }

    public EvaluationOptions withCancelled(BooleanSupplier next) {
        return new EvaluationOptions(generation, next, cache, draft, writeDisk, previousFingerprints, telemetry, instanceWorldY);
    }

    public EvaluationOptions withCache(EvaluationCache next) {
        return new EvaluationOptions(generation, cancelled, next, draft, writeDisk, previousFingerprints, telemetry, instanceWorldY);
    }

    public EvaluationOptions withDraft(boolean next) {
        return new EvaluationOptions(generation, cancelled, cache, next, writeDisk, previousFingerprints, telemetry, instanceWorldY);
    }

    public EvaluationOptions withWriteDisk(boolean next) {
        return new EvaluationOptions(generation, cancelled, cache, draft, next, previousFingerprints, telemetry, instanceWorldY);
    }

    public EvaluationOptions withTelemetry(EvaluationTelemetry next) {
        return new EvaluationOptions(generation, cancelled, cache, draft, writeDisk, previousFingerprints, next, instanceWorldY);
    }

    public EvaluationOptions withInstanceWorldY(int worldY) {
        return new EvaluationOptions(generation, cancelled, cache, draft, writeDisk, previousFingerprints, telemetry, worldY);
    }
}
