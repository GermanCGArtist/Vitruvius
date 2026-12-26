package dev.vitruvius.editor.workbench;

import dev.vitruvius.editor.core.Box;
import dev.vitruvius.editor.core.Vec3i;
import dev.vitruvius.editor.workbench.Diagnostic.Severity;
import dev.vitruvius.editor.workbench.GraphEvaluator.Cell;
import dev.vitruvius.editor.workbench.GraphEvaluator.Geometry;
import dev.vitruvius.editor.workbench.GraphEvaluator.Region;

import java.util.*;

/**
 * Pure-Java structural validation checks over evaluated {@link Geometry}: headroom clearance, floating/unsupported
 * blocks, merge overlap surfacing, and the Manhattan bot-safety preset. Runs headlessly without Minecraft bootstrap.
 */
public final class StructuralValidator {
    private StructuralValidator() {}

    public static final int MAX_DIAGNOSTIC_POSITIONS = GraphEvaluator.Geometry.MAX_OVERLAP_POSITIONS;
    public static final double MAX_CHEST_VERTICAL_REACH = 3.5;
    public static final long MAX_DUMP_AREA_VOLUME = 65_536L;
    private static final int DROP_HAZARD_DEPTH = 4;

    private static final Vec3i[] CARDINAL = {
            new Vec3i(1, 0, 0), new Vec3i(-1, 0, 0), new Vec3i(0, 0, 1), new Vec3i(0, 0, -1)
    };

    /** Flags walkable floor/stair blocks with fewer than {@code minimum} (default 2) clear non-solid blocks above. */
    public static List<Diagnostic> headroom(Origin source, Geometry geometry, double minimum) {
        int required = minimum > 0 ? Math.max(1, (int) Math.ceil(minimum)) : 2;
        return headroom(source, geometry, required, required);
    }

    static List<Diagnostic> headroom(Origin source, Geometry geometry, int floorMin, int stairMin) {
        if (geometry == null || geometry.blocks.isEmpty()) return List.of();
        List<Vec3i> badFloors = new ArrayList<>();
        List<Vec3i> badStairs = new ArrayList<>();
        for (var entry : geometry.blocks.entrySet()) {
            Vec3i p = entry.getKey();
            String state = entry.getValue().state();
            String id = shortId(state);
            boolean stair = isStairRamp(id, state);
            if (!stair && !isWalkableFloor(id, state)) continue;
            int need = stair ? stairMin : floorMin;
            // Non-stair solid blocks with a solid block directly above are walls/columns/foundations, not exposed floors.
            if (!stair) {
                Cell above1 = geometry.blocks.get(new Vec3i(p.x(), p.y() + 1, p.z()));
                if (above1 != null && !isPassableForHeadroom(above1.state())) continue;
            }
            if (!hasClearAbove(geometry, p, need)) {
                (stair ? badStairs : badFloors).add(p);
            }
        }
        List<Diagnostic> out = new ArrayList<>();
        if (!badFloors.isEmpty()) {
            badFloors.sort(POS_ORDER);
            out.add(diagnostic(source, "headroom-floor",
                    badFloors.size() == 1 ? "Low headroom above floor" : "Low headroom above " + badFloors.size() + " floor blocks",
                    "Needs at least " + floorMin + " clear blocks above walkable floor; first at " + fmtList(badFloors, 4) + ".",
                    badFloors, "Raise the ceiling or lower the floor."));
        }
        if (!badStairs.isEmpty()) {
            badStairs.sort(POS_ORDER);
            out.add(diagnostic(source, "headroom-stairs",
                    badStairs.size() == 1 ? "Low headroom above stair" : "Low headroom above " + badStairs.size() + " stair blocks",
                    "Stair ramp needs at least " + stairMin + " clear blocks above; first at " + fmtList(badStairs, 4) + ".",
                    badStairs, "Increase stairwell ceiling clearance above the ramp."));
        }
        return out;
    }

    /** Flags torches, wall/standing signs, beds, chests, and doors missing required support behind or below. */
    public static List<Diagnostic> floatingBlocks(Origin source, Geometry geometry) {
        if (geometry == null || geometry.blocks.isEmpty()) return List.of();
        List<Vec3i> torches = new ArrayList<>();
        List<Vec3i> signs = new ArrayList<>();
        List<Vec3i> beds = new ArrayList<>();
        List<Vec3i> chests = new ArrayList<>();
        List<Vec3i> doors = new ArrayList<>();

        for (var entry : geometry.blocks.entrySet()) {
            Vec3i p = entry.getKey();
            String state = entry.getValue().state();
            String id = shortId(state);
            if (isWallTorch(id)) {
                Vec3i behind = p.sub(facingOffset(property(state, "facing", "north")));
                if (!isWallSupport(stateAt(geometry, behind), true)) torches.add(p);
            } else if (isTorch(id)) {
                if (!isFloorSupport(stateAt(geometry, below(p)), SupportKind.TORCH)) torches.add(p);
            } else if (isWallSign(id)) {
                Vec3i behind = p.sub(facingOffset(property(state, "facing", "north")));
                if (!isWallSupport(stateAt(geometry, behind), false)) signs.add(p);
            } else if (isWallHangingSign(id)) {
                Vec3i side = perpOffset(property(state, "facing", "north"));
                boolean leftOk = isWallSupport(stateAt(geometry, p.add(side)), false);
                boolean rightOk = isWallSupport(stateAt(geometry, p.sub(side)), false);
                if (!leftOk && !rightOk) signs.add(p);
            } else if (isCeilingHangingSign(id)) {
                if (!isCeilingSupport(stateAt(geometry, above(p)))) signs.add(p);
            } else if (isStandingSign(id)) {
                if (!isFloorSupport(stateAt(geometry, below(p)), SupportKind.STANDING_SIGN)) signs.add(p);
            } else if (isBed(id)) {
                if (!isFloorSupport(stateAt(geometry, below(p)), SupportKind.BED)) beds.add(p);
            } else if (isChest(id)) {
                if (!isFloorSupport(stateAt(geometry, below(p)), SupportKind.CHEST)) chests.add(p);
            } else if (isDoor(id)) {
                boolean upper = "upper".equals(property(state, "half", "lower"));
                String belowState = stateAt(geometry, below(p));
                if (upper) {
                    String bid = shortId(belowState);
                    if (!isDoor(bid) || "upper".equals(property(belowState, "half", "lower"))) doors.add(p);
                } else if (!isFloorSupport(belowState, SupportKind.DOOR_LOWER)) {
                    doors.add(p);
                }
            }
        }

        List<Diagnostic> out = new ArrayList<>();
        addFloating(out, source, "floating-torch", "Floating torch", "Missing support block", torches, "Place a solid block below or behind the torch.");
        addFloating(out, source, "floating-sign", "Floating sign", "Missing support block", signs, "Attach signs to a solid block or chest.");
        addFloating(out, source, "floating-bed", "Floating bed", "Missing floor support below", beds, "Place solid blocks underneath the bed.");
        addFloating(out, source, "floating-chest", "Floating chest", "Missing support below", chests, "Place chests on a solid floor or another chest.");
        addFloating(out, source, "floating-door", "Floating door", "Missing door/floor support below", doors, "Place solid floor underneath the lower door half.");
        return out;
    }

    /** Surfaces recorded merge overlap positions (with node names where available) as diagnostics. */
    public static List<Diagnostic> mergeOverlaps(Origin source, Geometry geometry) {
        if (geometry == null || (geometry.overlaps <= 0 && geometry.overlapPositions.isEmpty())) return List.of();
        int total = Math.max(geometry.overlaps, geometry.overlapPositions.size());
        StringBuilder details = new StringBuilder();
        int shown = Math.min(4, geometry.overlapPositions.size());
        for (int i = 0; i < shown; i++) {
            if (i > 0) details.append(", ");
            Vec3i p = geometry.overlapPositions.get(i);
            details.append('(').append(p.x()).append(", ").append(p.y()).append(", ").append(p.z()).append(')');
            String who = geometry.overlapNodes.get(p);
            if (who == null) who = geometry.winners.get(p);
            if (who != null && !who.isBlank()) details.append(" [").append(who).append(']');
        }
        if (total > shown) details.append(" (+" + (total - shown) + " more)");
        String msg = details.isEmpty() ? total + " overlapping voxel placements detected." : "Collisions at " + details + ".";
        return List.of(diagnostic(source, "merge-overlaps",
                total == 1 ? "1 merge overlap" : total + " merge overlaps",
                msg, geometry.overlapPositions, "Cut or offset overlapping branches before merging."));
    }

    /**
     * Manhattan bot-safety preset: headroom (>=2 floor, >=3 stairs), unsupported blocks, merge overlaps, doors,
     * trapdoors, closed fence gates, 1.5-block bottom-slab jumps, hard hazards (lava/fire/cactus/campfire),
     * chest stacks with vertical reach > 3.5 blocks, dumpAreas box volumes > 65,536, drop hazards >= 4, and
     * pinched (< 2 wide) or sealed chest aisles.
     */
    public static List<Diagnostic> botSafety(Origin source, Geometry geometry, double minimum) {
        if (geometry == null) return List.of();
        int floorMin = Math.max(2, minimum > 0 ? (int) Math.round(minimum) : 2);
        int stairMin = Math.max(3, floorMin == 2 ? 3 : floorMin);

        List<Diagnostic> out = new ArrayList<>();
        out.addAll(headroom(source, geometry, floorMin, stairMin));
        out.addAll(floatingBlocks(source, geometry));
        out.addAll(mergeOverlaps(source, geometry));

        List<Vec3i> doors = new ArrayList<>();
        List<Vec3i> trapdoors = new ArrayList<>();
        List<Vec3i> closedGates = new ArrayList<>();
        List<Vec3i> slabJumps = new ArrayList<>();
        List<Vec3i> hazards = new ArrayList<>();
        List<Vec3i> drops = new ArrayList<>();
        Set<Vec3i> seenChestCols = new HashSet<>();
        List<Vec3i> highChests = new ArrayList<>();
        List<Vec3i> pinchedAisles = new ArrayList<>();

        int minY = Integer.MAX_VALUE;
        for (Vec3i p : geometry.blocks.keySet()) minY = Math.min(minY, p.y());

        for (var entry : geometry.blocks.entrySet()) {
            Vec3i p = entry.getKey();
            String state = entry.getValue().state();
            String id = shortId(state);

            if (isDoor(id)) {
                if (!"upper".equals(property(state, "half", "lower")) || !isDoor(shortId(stateAt(geometry, below(p))))) {
                    doors.add(p);
                }
            } else if (isTrapdoor(id)) {
                trapdoors.add(p);
            } else if (isFenceGate(id)) {
                if (!"true".equals(property(state, "open", "false"))) closedGates.add(p);
            } else if (isHardHazard(id)) {
                hazards.add(p);
            }

            if (isBottomSlab(id, state) && isPassableForHeadroom(stateAt(geometry, above(p)))) {
                for (Vec3i dir : CARDINAL) {
                    Vec3i upperNeighbor = new Vec3i(p.x() + dir.x(), p.y() + 1, p.z() + dir.z());
                    String nState = stateAt(geometry, upperNeighbor);
                    if (nState != null && isFullHeightWalkableTop(shortId(nState), nState)
                            && isPassableForHeadroom(stateAt(geometry, above(upperNeighbor)))) {
                        slabJumps.add(p);
                        break;
                    }
                }
            }

            if (isChest(id)) {
                Vec3i base = chestColumnBase(geometry, p);
                if (seenChestCols.add(base)) {
                    int topY = chestColumnTopY(geometry, base);
                    int feetY = nearestStandingFeetY(geometry, base);
                    double reach = (topY + 0.5) - feetY;
                    if (reach > MAX_CHEST_VERTICAL_REACH + 1e-6) {
                        highChests.add(new Vec3i(base.x(), topY, base.z()));
                    }
                    if (isChestAislePinchedOrBlocked(geometry, base)) {
                        pinchedAisles.add(base);
                    }
                }
            }

            if (isWalkableFloor(id, state) && hasClearAbove(geometry, p, floorMin)) {
                if (hasInteriorDropHazard(geometry, p, minY)) drops.add(p);
            }
        }

        if (!doors.isEmpty()) {
            doors.sort(POS_ORDER);
            out.add(diagnostic(source, "bot-doors",
                    doors.size() == 1 ? "Door blocks bot pathing" : doors.size() + " doors block bot pathing",
                    "Manhattan bots cannot reliably traverse doors; at " + fmtList(doors, 4) + ".",
                    doors, "Replace doors with open 2+ wide archways or rail thresholds."));
        }
        if (!trapdoors.isEmpty()) {
            trapdoors.sort(POS_ORDER);
            out.add(diagnostic(source, "bot-trapdoors",
                    trapdoors.size() == 1 ? "Trapdoor hazard" : trapdoors.size() + " trapdoor hazards",
                    "Trapdoors obstruct bot movement at " + fmtList(trapdoors, 4) + ".",
                    trapdoors, "Remove trapdoors from bot walkways and shafts."));
        }
        if (!closedGates.isEmpty()) {
            closedGates.sort(POS_ORDER);
            out.add(diagnostic(source, "bot-closed-gates",
                    closedGates.size() == 1 ? "Closed fence gate" : closedGates.size() + " closed fence gates",
                    "Closed fence gates block bot pathing at " + fmtList(closedGates, 4) + ".",
                    closedGates, "Set open=true or replace with open rail thresholds."));
        }
        if (!slabJumps.isEmpty()) {
            slabJumps.sort(POS_ORDER);
            out.add(diagnostic(source, "bot-slab-jumps",
                    slabJumps.size() == 1 ? "1.5-block bottom-slab jump" : slabJumps.size() + " 1.5-block bottom-slab jumps",
                    "Bottom slab next to +1 full block requires a 1.5-block jump at " + fmtList(slabJumps, 4) + ".",
                    slabJumps, "Use full blocks, top slabs, or bottom-half stairs instead."));
        }
        if (!hazards.isEmpty()) {
            hazards.sort(POS_ORDER);
            out.add(diagnostic(source, "bot-hazards",
                    hazards.size() == 1 ? "Hard bot hazard" : hazards.size() + " hard bot hazards",
                    "Lava/fire/cactus/campfire hazard at " + fmtList(hazards, 4) + ".",
                    hazards, "Remove or fully enclose hazards away from bot paths."));
        }
        if (!highChests.isEmpty()) {
            highChests.sort(POS_ORDER);
            out.add(diagnostic(source, "bot-chest-reach",
                    "Chest stack reach exceeds " + MAX_CHEST_VERTICAL_REACH + " blocks",
                    "Top chest vertical reach > 3.5 blocks above floor at " + fmtList(highChests, 4) + ".",
                    highChests, "Limit chest stacks to at most 4 chests above the aisle floor."));
        }
        if (!drops.isEmpty()) {
            drops.sort(POS_ORDER);
            out.add(diagnostic(source, "bot-drops",
                    drops.size() == 1 ? "Unguarded drop hazard" : drops.size() + " unguarded drop hazards",
                    "Open drop of " + DROP_HAZARD_DEPTH + "+ blocks without railing or stairs at " + fmtList(drops, 4) + ".",
                    drops, "Add guardrails or enclosed stairwells around floor cutouts."));
        }
        if (!pinchedAisles.isEmpty()) {
            pinchedAisles.sort(POS_ORDER);
            out.add(diagnostic(source, "bot-aisles",
                    pinchedAisles.size() == 1 ? "Narrow or blocked chest aisle" : pinchedAisles.size() + " narrow or blocked chest aisles",
                    "Storage chest has < 2-block aisle or no open standing side at " + fmtList(pinchedAisles, 4) + ".",
                    pinchedAisles, "Keep at least 2-block-wide walkable aisles between chest rows."));
        }

        checkDumpAreas(source, geometry, out);
        return out;
    }

    private static void checkDumpAreas(Origin source, Geometry geometry, List<Diagnostic> out) {
        int idx = 0;
        for (Region r : geometry.regions) {
            if (!isDumpArea(r)) continue;
            long vol = r.box().volume();
            if (vol > MAX_DUMP_AREA_VOLUME) {
                Box b = r.box();
                String label = r.metadata() != null && r.metadata().has("name") && !r.metadata().get("name").isJsonNull()
                        ? r.metadata().get("name").getAsString() : "dumpAreas";
                out.add(new Diagnostic("bot-dump-area-" + idx++, Severity.ERROR,
                        "Dump area '" + label + "' exceeds 65,536 blocks",
                        "Box volume is " + vol + " blocks (limit " + MAX_DUMP_AREA_VOLUME + "); size "
                                + b.size().x() + "x" + b.size().y() + "x" + b.size().z() + ".",
                        source, null, List.of(), List.of(), List.of(),
                        List.of(Vec3d.of(b.min())),
                        List.of(Vec3d.of(b.min()), Vec3d.of(b.maxExclusive().sub(GraphEvaluator.ONE))),
                        "Split into smaller dumpAreas boxes of at most 65,536 blocks each.",
                        List.of(), true, Placement.IDENTITY));
            }
        }
    }

    static boolean isDumpArea(Region r) {
        if (r == null || r.metadata() == null) return false;
        String name = r.metadata().has("name") && !r.metadata().get("name").isJsonNull()
                ? r.metadata().get("name").getAsString() : "";
        String role = r.metadata().has("role") && !r.metadata().get("role").isJsonNull()
                ? r.metadata().get("role").getAsString() : "";
        return name.toLowerCase(Locale.ROOT).contains("dump") || role.toLowerCase(Locale.ROOT).contains("dump");
    }

    private static void addFloating(List<Diagnostic> out, Origin source, String id, String singular, String detail,
                                    List<Vec3i> list, String suggestion) {
        if (list.isEmpty()) return;
        list.sort(POS_ORDER);
        String title = list.size() == 1 ? singular : list.size() + " " + pluralize(singular);
        out.add(diagnostic(source, id, title, detail + " at " + fmtList(list, 4) + ".", list, suggestion));
    }

    private static String pluralize(String singular) {
        if (singular.endsWith("ch")) return singular + "es";
        return singular + "s";
    }

    private static Diagnostic diagnostic(Origin source, String id, String title, String message,
                                         List<Vec3i> positions, String suggestion) {
        List<Vec3d> capped = new ArrayList<>(Math.min(MAX_DIAGNOSTIC_POSITIONS, positions.size()));
        for (int i = 0; i < positions.size() && capped.size() < MAX_DIAGNOSTIC_POSITIONS; i++) {
            capped.add(Vec3d.of(positions.get(i)));
        }
        return new Diagnostic(id, Severity.ERROR, title, message, source, null,
                List.of(), List.of(), List.of(), capped, List.of(), suggestion, List.of(), true, Placement.IDENTITY);
    }

    private static final Comparator<Vec3i> POS_ORDER =
            Comparator.comparingInt(Vec3i::y).thenComparingInt(Vec3i::x).thenComparingInt(Vec3i::z);

    private static String fmtList(List<Vec3i> pts, int limit) {
        StringBuilder sb = new StringBuilder();
        int n = Math.min(limit, pts.size());
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(", ");
            Vec3i p = pts.get(i);
            sb.append('(').append(p.x()).append(", ").append(p.y()).append(", ").append(p.z()).append(')');
        }
        if (pts.size() > n) sb.append(" (+" + (pts.size() - n) + " more)");
        return sb.toString();
    }

    private static boolean hasClearAbove(Geometry geometry, Vec3i p, int count) {
        for (int dy = 1; dy <= count; dy++) {
            Cell above = geometry.blocks.get(new Vec3i(p.x(), p.y() + dy, p.z()));
            if (above != null && !isPassableForHeadroom(above.state())) return false;
        }
        return true;
    }

    private static Vec3i chestColumnBase(Geometry g, Vec3i p) {
        int y = p.y();
        while (isChest(shortId(stateAt(g, new Vec3i(p.x(), y - 1, p.z()))))) y--;
        return new Vec3i(p.x(), y, p.z());
    }

    private static int chestColumnTopY(Geometry g, Vec3i base) {
        int y = base.y();
        while (isChest(shortId(stateAt(g, new Vec3i(base.x(), y + 1, base.z()))))) y++;
        return y;
    }

    private static int nearestStandingFeetY(Geometry g, Vec3i base) {
        int lowestFeet = Integer.MAX_VALUE;
        for (Vec3i dir : CARDINAL) {
            int nx = base.x() + dir.x(), nz = base.z() + dir.z();
            for (int floorY = base.y() - 1; floorY >= base.y() - 3; floorY--) {
                String st = stateAt(g, new Vec3i(nx, floorY, nz));
                if (st == null) continue;
                String id = shortId(st);
                if (!isWalkableFloor(id, st) && !isStairRamp(id, st)) continue;
                if (isPassableForHeadroom(stateAt(g, new Vec3i(nx, floorY + 1, nz)))
                        && isPassableForHeadroom(stateAt(g, new Vec3i(nx, floorY + 2, nz)))) {
                    lowestFeet = Math.min(lowestFeet, floorY + 1);
                    break;
                }
            }
        }
        return lowestFeet == Integer.MAX_VALUE ? base.y() : lowestFeet;
    }

    private static boolean isChestAislePinchedOrBlocked(Geometry g, Vec3i base) {
        String baseState = stateAt(g, base);
        Vec3i front = baseState == null ? new Vec3i(0, 0, -1) : facingOffset(property(baseState, "facing", "north"));
        Vec3i frontAdj = base.add(front);
        if (isPassableForHeadroom(stateAt(g, frontAdj))) {
            Vec3i across = frontAdj.add(front);
            if (isChest(shortId(stateAt(g, across)))) return true;
        }
        int openSides = 0;
        for (Vec3i dir : CARDINAL) {
            Vec3i adj = new Vec3i(base.x() + dir.x(), base.y(), base.z() + dir.z());
            if (isPassableForHeadroom(stateAt(g, adj))) openSides++;
        }
        return openSides == 0;
    }

    private static boolean isIn2x2WalkablePatch(Geometry g, Vec3i p) {
        for (int dx = -1; dx <= 0; dx++) {
            for (int dz = -1; dz <= 0; dz++) {
                boolean all = true;
                for (int ix = 0; ix <= 1 && all; ix++) {
                    for (int iz = 0; iz <= 1; iz++) {
                        String st = stateAt(g, new Vec3i(p.x() + dx + ix, p.y(), p.z() + dz + iz));
                        if (st == null || !isWalkableFloor(shortId(st), st)) { all = false; break; }
                    }
                }
                if (all) return true;
            }
        }
        return false;
    }

    private static boolean hasInteriorDropHazard(Geometry g, Vec3i p, int minY) {
        if (!isIn2x2WalkablePatch(g, p) && !isPassableForHeadroom(stateAt(g, below(p)))) return false;
        for (Vec3i dir : CARDINAL) {
            int nx = p.x() + dir.x(), nz = p.z() + dir.z();
            // Guardrail / wall at feet+1 or head level protects the edge.
            if (!isPassableForHeadroom(stateAt(g, new Vec3i(nx, p.y() + 1, nz)))
                    || !isPassableForHeadroom(stateAt(g, new Vec3i(nx, p.y() + 2, nz)))) continue;
            boolean safeStep = false;
            for (int dy = 0; dy >= -(DROP_HAZARD_DEPTH - 1); dy--) {
                String st = stateAt(g, new Vec3i(nx, p.y() + dy, nz));
                if (st != null && !isPassableForHeadroom(st)) { safeStep = true; break; }
            }
            if (safeStep) continue;
            // Only flag when a lower block exists inside that column (so open platform edges aren't flagged).
            for (int checkY = p.y() - DROP_HAZARD_DEPTH; checkY >= minY; checkY--) {
                String lower = stateAt(g, new Vec3i(nx, checkY, nz));
                if (lower != null && !isPassableForHeadroom(lower)) return true;
            }
        }
        return false;
    }

    private enum SupportKind { TORCH, STANDING_SIGN, BED, CHEST, DOOR_LOWER }

    private static String stateAt(Geometry g, Vec3i p) {
        Cell c = g.blocks.get(p);
        return c == null ? null : c.state();
    }

    private static Vec3i below(Vec3i p) { return new Vec3i(p.x(), p.y() - 1, p.z()); }
    private static Vec3i above(Vec3i p) { return new Vec3i(p.x(), p.y() + 1, p.z()); }

    private static Vec3i facingOffset(String facing) {
        return switch (facing) {
            case "south" -> new Vec3i(0, 0, 1);
            case "east" -> new Vec3i(1, 0, 0);
            case "west" -> new Vec3i(-1, 0, 0);
            default -> new Vec3i(0, 0, -1);
        };
    }

    private static Vec3i perpOffset(String facing) {
        return ("east".equals(facing) || "west".equals(facing)) ? new Vec3i(0, 0, 1) : new Vec3i(1, 0, 0);
    }

    private static boolean isFloorSupport(String belowState, SupportKind kind) {
        if (belowState == null) return false;
        String id = shortId(belowState);
        if (isAir(id) || isFluid(id) || isHardHazard(id) || isPassableForHeadroom(belowState)) return false;
        if (isTorch(id) || isSign(id) || isBed(id) || isDoor(id) || isTrapdoor(id) || isFenceGate(id)) return false;
        return switch (kind) {
            case TORCH -> !isChest(id) && !isBottomSlab(id, belowState)
                    && !(isStairs(id) && !"top".equals(property(belowState, "half", "bottom")))
                    && !id.endsWith("_pane") && !id.equals("iron_bars");
            case BED, DOOR_LOWER -> !isChest(id) && !isBottomSlab(id, belowState) && !isStairs(id)
                    && !id.endsWith("_fence") && !id.endsWith("_wall") && !id.endsWith("_pane") && !id.equals("iron_bars");
            case CHEST -> !(isStairs(id) && !"top".equals(property(belowState, "half", "bottom")))
                    && !id.endsWith("_fence") && !id.endsWith("_wall") && !id.endsWith("_pane") && !id.equals("iron_bars");
            case STANDING_SIGN -> true;
        };
    }

    private static boolean isWallSupport(String behindState, boolean forTorch) {
        if (behindState == null) return false;
        String id = shortId(behindState);
        if (isAir(id) || isFluid(id) || isHardHazard(id) || isPassableForHeadroom(behindState)) return false;
        if (isTorch(id) || isSign(id) || isBed(id) || isDoor(id) || isTrapdoor(id)) return false;
        if (forTorch) {
            return !isChest(id) && !isSlab(id) && !isStairs(id)
                    && !id.endsWith("_fence") && !id.endsWith("_wall") && !id.endsWith("_pane") && !id.equals("iron_bars");
        }
        return true;
    }

    private static boolean isCeilingSupport(String aboveState) {
        if (aboveState == null) return false;
        String id = shortId(aboveState);
        if (isAir(id) || isFluid(id) || isHardHazard(id) || isPassableForHeadroom(aboveState)) return false;
        return !isTorch(id) && !isSign(id) && !isBed(id) && !isDoor(id);
    }

    private static boolean isWalkableFloor(String id, String state) {
        if (isPassableForHeadroom(state) || isFluid(id) || isHardHazard(id)) return false;
        if (isStairs(id) || isBed(id) || isChest(id) || isDoor(id) || isTrapdoor(id) || isFenceGate(id)) return false;
        if (id.endsWith("_fence") || id.endsWith("_wall") || id.endsWith("_pane") || id.equals("iron_bars")) return false;
        if (id.endsWith("_leaves") || isCeilingHangingSign(id)) return false;
        if (id.endsWith("shulker_box") || id.endsWith("_anvil") || id.equals("anvil")) return false;
        return switch (id) {
            case "furnace", "blast_furnace", "smoker", "crafting_table", "barrel", "enchanting_table",
                 "brewing_stand", "grindstone", "stonecutter", "loom", "cartography_table", "smithing_table",
                 "lectern", "composter", "cauldron", "water_cauldron", "lava_cauldron", "powder_snow_cauldron",
                 "hopper", "dispenser", "dropper", "beacon", "bell", "lantern", "soul_lantern",
                 "chain", "iron_chain", "lightning_rod", "end_rod" -> false;
            default -> true;
        };
    }

    private static boolean isFullHeightWalkableTop(String id, String state) {
        if (isBottomSlab(id, state)) return false;
        return isWalkableFloor(id, state) || isStairRamp(id, state);
    }

    private static boolean isStairRamp(String id, String state) {
        return isStairs(id) && !"top".equals(property(state, "half", "bottom"));
    }

    static boolean isPassableForHeadroom(String state) {
        if (state == null) return true;
        String id = shortId(state);
        if (isAir(id) || isTorch(id)) return true;
        if (isSign(id) && !isCeilingHangingSign(id)) return true;
        if (id.endsWith("_button") || id.endsWith("_pressure_plate") || id.endsWith("_carpet")
                || id.endsWith("_banner") || id.endsWith("_wall_banner")) return true;
        if (id.equals("snow")) {
            String layers = property(state, "layers", "1");
            try { return Integer.parseInt(layers) <= 2; } catch (NumberFormatException e) { return true; }
        }
        return switch (id) {
            case "rail", "powered_rail", "detector_rail", "activator_rail", "lever",
                 "moss_carpet", "pale_moss_carpet", "redstone_wire", "tripwire", "tripwire_hook",
                 "ladder", "vine", "glow_lichen", "short_grass", "tall_grass", "fern", "large_fern",
                 "dead_bush", "dandelion", "poppy", "blue_orchid", "allium", "azure_bluet", "oxeye_daisy",
                 "cornflower", "lily_of_the_valley", "torchflower", "sugar_cane", "bamboo_sapling" -> true;
            default -> false;
        };
    }

    static String shortId(String state) {
        if (state == null || state.isBlank()) return "";
        String s = state.strip();
        int open = s.indexOf('[');
        if (open >= 0) s = s.substring(0, open);
        s = s.toLowerCase(Locale.ROOT);
        int colon = s.indexOf(':');
        return colon >= 0 ? s.substring(colon + 1) : s;
    }

    static String property(String state, String key, String fallback) {
        if (state == null) return fallback;
        int open = state.indexOf('['), close = state.indexOf(']');
        if (open < 0 || close <= open) return fallback;
        String prefix = key.toLowerCase(Locale.ROOT) + "=";
        for (String part : state.substring(open + 1, close).split(",")) {
            String s = part.strip().toLowerCase(Locale.ROOT);
            if (s.startsWith(prefix)) return s.substring(prefix.length()).strip();
        }
        return fallback;
    }

    private static boolean isAir(String id) { return id.isEmpty() || id.equals("air") || id.equals("cave_air") || id.equals("void_air"); }
    private static boolean isFluid(String id) { return id.equals("water") || id.equals("flowing_water") || id.equals("lava") || id.equals("flowing_lava") || id.equals("bubble_column"); }
    private static boolean isTorch(String id) { return id.equals("torch") || id.endsWith("_torch"); }
    private static boolean isWallTorch(String id) { return id.equals("wall_torch") || id.endsWith("_wall_torch"); }
    private static boolean isSign(String id) { return id.endsWith("_sign"); }
    private static boolean isWallSign(String id) { return id.endsWith("_wall_sign") && !id.endsWith("_wall_hanging_sign"); }
    private static boolean isWallHangingSign(String id) { return id.endsWith("_wall_hanging_sign"); }
    private static boolean isCeilingHangingSign(String id) { return id.endsWith("_hanging_sign") && !id.endsWith("_wall_hanging_sign"); }
    private static boolean isStandingSign(String id) { return id.endsWith("_sign") && !id.endsWith("_wall_sign") && !id.endsWith("_hanging_sign"); }
    private static boolean isBed(String id) { return id.endsWith("_bed"); }
    private static boolean isChest(String id) { return id.equals("chest") || id.equals("trapped_chest") || id.equals("ender_chest") || id.equals("copper_chest") || id.endsWith("_copper_chest"); }
    private static boolean isDoor(String id) { return id.endsWith("_door") && !id.endsWith("_trapdoor"); }
    private static boolean isTrapdoor(String id) { return id.endsWith("_trapdoor"); }
    private static boolean isFenceGate(String id) { return id.endsWith("_fence_gate"); }
    private static boolean isStairs(String id) { return id.endsWith("_stairs"); }
    private static boolean isSlab(String id) { return id.endsWith("_slab"); }
    private static boolean isBottomSlab(String id, String state) { return isSlab(id) && "bottom".equals(property(state, "type", "bottom")); }
    private static boolean isHardHazard(String id) { return id.equals("lava") || id.equals("flowing_lava") || id.equals("fire") || id.equals("soul_fire") || id.equals("cactus") || id.equals("campfire") || id.equals("soul_campfire"); }
}
