package dev.vitruvius.editor.view;

import dev.vitruvius.editor.EditorSession;
import dev.vitruvius.editor.core.AssemblyNode;
import dev.vitruvius.editor.workbench.AlignmentData;
import dev.vitruvius.editor.workbench.RouteModel;
import dev.vitruvius.editor.workbench.RouteProfileSolver;
import imgui.ImGui;
import imgui.type.ImBoolean;
import imgui.type.ImInt;
import imgui.type.ImFloat;

import java.util.Locale;

/**
 * Central Elevation, Fallback Surface Datum, and Embankment Base panel for route-enabled HDAs.
 * Supports overall datum, independent lower/upper road controls, descent presets (+10/+6/0 & hillside),
 * live grade/clearance readouts, legacy-profile selection, and lakebed shell extension controls.
 */
final class ElevationPanel {
    private ElevationPanel() {}

    static void draw(EditorSession s, AssemblyNode owner) {
        if (!ImGui.collapsingHeader("Elevation & Terrain Datum##elev_" + owner.id())) return;
        var data = RouteModel.fromOverrides(owner.paramOverrides());
        var elev = data.elevation();
        var emb = data.embankment();
        int worldY = s.scene().worldTransform(owner).pos().y();
        boolean changed = false;

        // World-space fallback surface Y datum (keeps legacy local defaults distinct!)
        ImBoolean useWorldFb = new ImBoolean(data.useWorldFallback());
        if (ImGui.checkbox("Use World Fallback Surface Y", useWorldFb)) {
            int defWorld = data.fallbackWorldY() != null ? data.fallbackWorldY() : worldY + 42;
            data = data.withFallbackWorldY(defWorld, useWorldFb.get());
            changed = true;
        }
        if (data.useWorldFallback()) {
            ImInt fbY = new ImInt(data.fallbackWorldY() != null ? data.fallbackWorldY() : worldY + 42);
            if (ImGui.inputInt("World Surface Y", fbY)) {
                data = data.withFallbackWorldY(fbY.get(), true);
                changed = true;
            }
            int localFb = RouteModel.PaintData.EMPTY.resolveFallbackLocalY(0, 0);
            localFb = dev.vitruvius.editor.workbench.TerrainProfile.worldToLocalY(fbY.get(), worldY);
            ImGui.textDisabled(String.format(Locale.ROOT,
                    "Instance at world Y%d -> local fallback = %d (cover at local 0: %d, at local +10: %d)",
                    worldY, localFb, localFb, localFb - 10));
        } else {
            ImGui.textDisabled("Using legacy HDA local Fallback_Surface_Y");
            if (ImGui.smallButton("Migrate to World Y56")) {
                data = data.withFallbackWorldY(56, true);
                changed = true;
            }
        }

        ImGui.separator();
        ImBoolean legacy = new ImBoolean(elev.useLegacyProfile());
        if (ImGui.checkbox("Keep Legacy Vertical Profile", legacy)) {
            elev = new RouteModel.ElevationConfig(
                    legacy.get(), elev.datumWorldY(), elev.lowerBaseY(), elev.upperCrossingY(),
                    elev.upperStartEndY(), elev.upperFinishEndY(), elev.upperHoldStart(), elev.upperHoldFinish(),
                    elev.lowerStartEndY(), elev.lowerFinishEndY(), elev.lowerHoldStart(), elev.lowerHoldFinish(),
                    elev.maxGradeRun(), elev.gradeTransitionLength(), elev.minCrossingClearance()
            );
            changed = true;
        }

        if (!elev.useLegacyProfile()) {
            // Quick presets for upper road at +10
            ImGui.text("Upper road presets:");
            ImGui.sameLine();
            if (ImGui.smallButton("Stay +10")) {
                elev = withUpperEnds(elev, 10, 10, 10);
                changed = true;
            }
            ImGui.sameLine();
            if (ImGui.smallButton("End +6")) {
                elev = withUpperEnds(elev, 10, 6, 6);
                changed = true;
            }
            ImGui.sameLine();
            if (ImGui.smallButton("End 0")) {
                elev = withUpperEnds(elev, 10, 0, 0);
                changed = true;
            }
            ImGui.sameLine();
            if (ImGui.smallButton("Hillside")) {
                elev = withUpperEnds(elev, 10, 10, 0);
                changed = true;
            }

            ImInt lowBase = new ImInt(elev.lowerBaseY());
            ImInt upCross = new ImInt(elev.upperCrossingY());
            ImInt upStart = new ImInt(elev.upperStartEndY());
            ImInt upEnd = new ImInt(elev.upperFinishEndY());
            ImInt holdS = new ImInt(elev.upperHoldStart());
            ImInt holdE = new ImInt(elev.upperHoldFinish());
            ImInt maxRun = new ImInt(elev.maxGradeRun());
            ImInt trans = new ImInt(elev.gradeTransitionLength());
            ImInt minClr = new ImInt(elev.minCrossingClearance());

            boolean edited = false;
            edited |= ImGui.inputInt("Lower Base Y (local)", lowBase);
            edited |= ImGui.inputInt("Upper Crossing Y (local)", upCross);
            edited |= ImGui.inputInt("Upper Start End Y", upStart);
            edited |= ImGui.inputInt("Upper Finish End Y", upEnd);
            edited |= ImGui.inputInt("Hold Length Start (m)", holdS);
            edited |= ImGui.inputInt("Hold Length Finish (m)", holdE);
            edited |= ImGui.inputInt("Max Grade Run (1:N)", maxRun);
            edited |= ImGui.inputInt("Transition Length (m)", trans);
            edited |= ImGui.inputInt("Min Crossing Clearance", minClr);
            if (edited) {
                elev = new RouteModel.ElevationConfig(
                        false, worldY, lowBase.get(), upCross.get(),
                        upStart.get(), upEnd.get(), holdS.get(), holdE.get(),
                        elev.lowerStartEndY(), elev.lowerFinishEndY(), elev.lowerHoldStart(), elev.lowerHoldFinish(),
                        Math.max(1, maxRun.get()), Math.max(0, trans.get()), Math.max(1, minClr.get())
                );
                changed = true;
            }

            int clearance = elev.upperCrossingY() - elev.lowerBaseY();
            var diagS = RouteProfileSolver.validateGrade("Upper-Start", elev.upperHoldStart(), 274, elev.upperCrossingY(), elev.upperStartEndY(), elev.maxGradeRun());
            var diagE = RouteProfileSolver.validateGrade("Upper-Finish", elev.upperHoldFinish(), 274, elev.upperCrossingY(), elev.upperFinishEndY(), elev.maxGradeRun());
            ImGui.textDisabled("Clearance at crossing: " + clearance + " blocks (world lower Y" + (worldY + elev.lowerBaseY()) + ", upper Y" + (worldY + elev.upperCrossingY()) + ")");
            if (clearance < elev.minCrossingClearance()) {
                Ui.colored(0xFF5555, "Clearance below minimum (" + elev.minCrossingClearance() + ") — raise Upper Crossing Y");
            }
            if (diagS != null) Ui.colored(0xFF5555, diagS.message() + " — " + diagS.remedy());
            if (diagE != null) Ui.colored(0xFF5555, diagE.message() + " — " + diagE.remedy());
        }

        // Embankment / lakebed base settings
        ImGui.separator();
        ImGui.text("Embankment / Lakebed Base");
        var modes = AlignmentData.BaseMode.values();
        if (ImGui.beginCombo("Base Mode", emb.baseMode().name())) {
            for (var bm : modes) {
                if (ImGui.selectable(bm.name(), bm == emb.baseMode())) {
                    emb = new AlignmentData.EmbankmentSettings(bm, emb.fixedWorldY(), emb.relativeDepth(),
                            emb.extraDownward(), emb.embedDepth(), emb.maxDepth(), emb.toeWidth(), emb.sideSlope());
                    changed = true;
                }
            }
            ImGui.endCombo();
        }
        ImInt fixedY = new ImInt(emb.fixedWorldY());
        ImInt relD = new ImInt(emb.relativeDepth());
        ImInt extraD = new ImInt(emb.extraDownward());
        ImInt embedD = new ImInt(emb.embedDepth());
        ImInt maxD = new ImInt(emb.maxDepth());
        ImInt toeW = new ImInt(emb.toeWidth());
        ImFloat slope = new ImFloat((float) emb.sideSlope());
        boolean embChanged = false;
        if (emb.baseMode() == AlignmentData.BaseMode.FIXED_WORLD_Y) embChanged |= ImGui.inputInt("Fixed World Y", fixedY);
        if (emb.baseMode() == AlignmentData.BaseMode.RELATIVE_DEPTH) embChanged |= ImGui.inputInt("Relative Depth", relD);
        embChanged |= ImGui.inputInt("Extra Downward", extraD);
        embChanged |= ImGui.inputInt("Embed Depth", embedD);
        embChanged |= ImGui.inputInt("Max Depth Limit", maxD);
        embChanged |= ImGui.inputInt("Toe Width", toeW);
        embChanged |= ImGui.sliderFloat("Side Slope (H:V)", slope.getData(), 0.5f, 4.0f);
        if (embChanged) {
            emb = new AlignmentData.EmbankmentSettings(emb.baseMode(), fixedY.get(), relD.get(),
                    extraD.get(), embedD.get(), maxD.get(), toeW.get(), slope.get());
            changed = true;
        }

        if (changed) {
            data = data.withElevation(elev).withEmbankment(emb);
            s.undoStack().breakMerge();
            s.setAssetControl(owner, RouteModel.OVERRIDE_KEY, RouteModel.toJson(data));
            s.undoStack().breakMerge();
        }
    }

    private static RouteModel.ElevationConfig withUpperEnds(RouteModel.ElevationConfig e, int cross, int startEnd, int finishEnd) {
        return new RouteModel.ElevationConfig(false, e.datumWorldY(), e.lowerBaseY(), cross, startEnd, finishEnd,
                e.upperHoldStart(), e.upperHoldFinish(), e.lowerStartEndY(), e.lowerFinishEndY(),
                e.lowerHoldStart(), e.lowerHoldFinish(), e.maxGradeRun(), e.gradeTransitionLength(), e.minCrossingClearance());
    }
}
