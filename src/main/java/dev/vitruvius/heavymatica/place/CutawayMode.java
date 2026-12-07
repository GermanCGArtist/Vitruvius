package dev.vitruvius.heavymatica.place;

/** How a placement's terrain cutaway and outlines are shown: full cutaway + outline, cutaway only, wireframe only, or off. */
public enum CutawayMode {
    ON,
    CUTAWAY_ONLY,
    WIREFRAME,
    OFF;

    public boolean cutsTerrain() {
        return this == ON || this == CUTAWAY_ONLY;
    }

    public boolean showsWireframe() {
        return this == ON || this == WIREFRAME;
    }

    public String label() {
        return switch (this) {
            case ON -> "ON";
            case CUTAWAY_ONLY -> "CUT ONLY";
            case WIREFRAME -> "WIREFRAME";
            case OFF -> "OFF";
        };
    }

    public CutawayMode next() {
        return switch (this) {
            case ON -> CUTAWAY_ONLY;
            case CUTAWAY_ONLY -> WIREFRAME;
            case WIREFRAME -> OFF;
            case OFF -> ON;
        };
    }
}
