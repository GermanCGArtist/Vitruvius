package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.io.AssemblyIo;

import java.util.Optional;

/**
 * Generic detection of optional native draft-while-dragging capabilities on procedural assemblies.
 *
 * <p>No asset-specific names are hardcoded. An assembly opts in either by setting
 * {@code extra.draftControl} / {@code extra.asset.draftControl} (input ID or name), or by exposing
 * a boolean/toggle {@code NUMBER_INPUT} in a {@code "Preview"} folder that drives a {@code SWITCH}
 * node's {@code index} socket (directly or through a nested {@code ASSEMBLY} input).
 */
public final class DraftCapability {
    private DraftCapability() {}

    /** Returns the root input node acting as the draft/layout toggle, or empty if unsupported. */
    public static Optional<AssemblyGraph.Node> detect(AssemblyIo.Lasm assembly) {
        if (assembly == null || assembly.graph == null) return Optional.empty();
        // 1. Explicit metadata opt-in
        String explicit = readExplicit(assembly);
        if (explicit != null && !explicit.isBlank()) {
            for (AssemblyGraph.Node n : assembly.graph.nodes) {
                if (n.op == AssemblyGraph.Op.NUMBER_INPUT && (explicit.equals(n.id) || explicit.equals(n.name))) {
                    return Optional.of(n);
                }
            }
        }
        // 2. Structural heuristic: toggle NUMBER_INPUT in "Preview" folder feeding a SWITCH index
        for (AssemblyGraph.Node n : assembly.graph.nodes) {
            if (n.op != AssemblyGraph.Op.NUMBER_INPUT) continue;
            boolean isToggle = n.integer && n.paramUi != null
                    && (n.paramUi.widget == ParamUiSpec.Widget.TOGGLE
                    || (Double.valueOf(0.0).equals(n.paramUi.min) && Double.valueOf(1.0).equals(n.paramUi.max)));
            boolean inPreviewFolder = n.paramUi != null && "preview".equalsIgnoreCase(n.paramUi.folder.strip());
            if (isToggle && inPreviewFolder && feedsSwitchIndex(assembly.graph, n.id)) {
                return Optional.of(n);
            }
        }
        return Optional.empty();
    }

    private static String readExplicit(AssemblyIo.Lasm assembly) {
        if (assembly.extra == null) return null;
        if (assembly.extra.has("draftControl") && assembly.extra.get("draftControl").isJsonPrimitive()) {
            return assembly.extra.get("draftControl").getAsString();
        }
        if (assembly.extra.has("asset") && assembly.extra.get("asset").isJsonObject()) {
            var asset = assembly.extra.getAsJsonObject("asset");
            if (asset.has("draftControl") && asset.get("draftControl").isJsonPrimitive()) {
                return asset.get("draftControl").getAsString();
            }
        }
        return null;
    }

    private static boolean feedsSwitchIndex(AssemblyGraph graph, String inputId) {
        for (AssemblyGraph.Node n : graph.nodes) {
            for (var e : n.inputs.entrySet()) {
                if (!AssemblyGraph.sourceId(e.getValue()).equals(inputId)) continue;
                String socket = e.getKey();
                if (n.op == AssemblyGraph.Op.SWITCH && "index".equals(socket)) return true;
                if (n.op == AssemblyGraph.Op.ASSEMBLY && n.assembly != null && n.bodySocket(socket)) {
                    if (feedsSwitchIndex(n.assembly, socket)) return true;
                }
            }
        }
        return false;
    }
}
