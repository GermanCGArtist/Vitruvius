"""Regenerate the modular procedural highway Workbench HDAs (.vgs) from shared SOP stages.

Produces:
  highway/highway_roadway_hda.vgs
  highway/highway_trench_hda.vgs
  highway/highway_tunnel_hda.vgs
  highway/highway_bridge_hda.vgs
  highway/highway_alignment_hda.vgs

Every generated Python SOP strictly obeys Vitruvius's sandbox subset
(no classes, no try/except, no imports besides math/random).
"""
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1] / "highway"
ROOT.mkdir(exist_ok=True)

# ------------------------------------------------------------------------------
# Control definitions: key -> (py_type, label, default, lo, hi, folder, unit, tooltip)
# ------------------------------------------------------------------------------
CONTROLS = {
    # Alignment
    "preview_length": ("int", "Preview Length", 32, 2, 2048, "Alignment", "blocks", "Preview length when no Highway_Route curve is wired."),
    "zone_mode": ("int", "Zone_Mode", 0, 0, 6, "Alignment", "", "Manual zone override when no terrain data is sampled: 0=Auto, 1=AT_GRADE, 2=EMBANKMENT, 3=BRIDGE, 4=TRENCH, 5=LOW_TUNNEL, 6=DEEP_TUNNEL."),
    "grade_1_in_N": ("int", "Grade 1 in N", 8, 1, 32, "Alignment", "blocks", "Target longitudinal run per 1-block rise/drop (for standalone preview & grade validation)."),
    "grade_mode": ("int", "Grade Mode", 0, 0, 1, "Alignment", "", "0=Full-block steps, 1=Slab ramp curbs/edges (warns on basalt & markings)."),
    # Roadway
    "profile": ("int", "profile", 0, 0, 4, "Roadway", "", "0=Bundesstrasse (17w / 13w bridge&tunnel), 1=Autobahn 1x (20w), 2=Autobahn 2x (50w/48w), 3=Custom, 4=Bundesstrasse Compact (13w)."),
    "outer_shoulder": ("int", "outer_shoulder", 1, 0, 1, "Roadway", "", "Autobahn 2x outer verge toggle: 1=50w (matches 2x_A), 0=48w (matches 2x_b)."),
    "lanes": ("int", "Lanes Per Dir", 2, 1, 6, "Roadway", "", "Custom preset lanes per carriageway direction."),
    "lane_width": ("int", "Lane Width", 3, 2, 6, "Roadway", "blocks", "Custom preset width of each basalt driving lane."),
    "shoulder": ("int", "Shoulder Width", 3, 0, 8, "Roadway", "blocks", "Custom preset outer emergency shoulder width."),
    "median": ("int", "Median Width", 6, 0, 12, "Roadway", "blocks", "Custom preset central dirt median width (dual carriageway)."),
    "outer_verge": ("int", "Outer Verge", 4, 0, 8, "Roadway", "blocks", "Custom preset outer dirt/grass verge beyond noise fence."),
    "dual_carriageway": ("int", "Dual Carriageway", 1, 0, 1, "Roadway", "", "Custom preset: 1=Mirrored dual carriageway with median, 0=Single carriageway."),
    "fence": ("int", "Noise Fence", 1, 0, 1, "Roadway", "", "Outer smooth_stone post + iron_bars noise fence (Autobahn 2x & Custom)."),
    "lights": ("int", "Lighting Mode", 1, 0, 2, "Roadway", "", "0=None, 1=Periodic every 4 blocks, 2=Scattered (matches surface_a / segment_01 / 1x_b / 2x_b)."),
    "incline_posts": ("int", "Incline Posts", 1, 0, 1, "Roadway", "", "Place 2-high stone_brick_wall end markers at 1:N elevation steps."),
    # Earthworks
    "slope_run": ("int", "Slope Run", 1, 1, 3, "Earthworks", "blocks", "Horizontal blocks per vertical rise of flared trench/embankment slopes (1=45 deg)."),
    "extra_margin": ("int", "Extra Margin", 0, 0, 16, "Earthworks", "blocks", "Additional flat trench floor margin added to each side."),
    "trench_depth": ("int", "Trench_Depth", 15, 1, 48, "Earthworks", "blocks", "Fallback trench excavation depth when no terrain profile is loaded."),
    "drain": ("int", "Drainage Slot", 1, 0, 1, "Earthworks", "", "Lower central trench drainage channel by 1 block (matches Trench_bundesstra_e_standart_b)."),
    "vented": ("int", "Vented Trench", 0, 0, 1, "Earthworks", "", "Build vented retaining-wall trench geometry (matches tunnel_trench_low_var_01_a)."),
    "backing": ("int", "Backing Thickness", 3, 0, 16, "Earthworks", "blocks", "Stone-brick backing layers beneath embankment slopes."),
    "emit_clear": ("int", "Emit CLEAR", 1, 0, 1, "Earthworks", "", "Emit Earthworks/CLEAR boxes for vegetation/overburden above solid ground."),
    "emit_protect": ("int", "Emit PROTECT", 1, 0, 1, "Earthworks", "", "Emit Earthworks/PROTECT foundation boxes under roadbeds and pier footings."),
    # Structures
    "pier_style": ("int", "Pier Style", 0, 0, 2, "Structures", "", "0=H_FRAME (collum-H_01), 1=Y_FRAME (collum-Y_01), 2=LARGE_Y (collum_-Y_large_A)."),
    "spacing": ("int", "Pier Spacing", 16, 8, 96, "Structures", "blocks", "Longitudinal spacing between bridge piers (default 16)."),
    "floor_y": ("int", "Floor Y", -18, -256, 256, "Structures", "blocks", "Fallback bottom Y elevation for piers when neither terrain nor Support_Floor hits."),
    "footings": ("int", "Pier Footings", 1, 0, 1, "Structures", "", "Add flared smooth_stone footings seated on riverbed / Support_Floor / Floor Y."),
    "include_deck": ("int", "Include Bridge Deck", 1, 0, 1, "Structures", "", "1=Emit bridge deck in standalone HDA, 0=Disable when paired with Roadway stage."),
    "deep": ("int", "Deep Tunnel", 0, 0, 1, "Structures", "", "0=LOW_TUNNEL box+ribs, 1=DEEP_TUNNEL vaulted arch (auto-set by zone mode in Alignment)."),
    "twin": ("int", "Twin Bore", 0, 0, 1, "Structures", "", "Split dual-carriageway Autobahn 2x tunnels into two parallel bores with center wall."),
    "portal": ("int", "Portal Style", 0, 0, 3, "Structures", "", "0=overhang_curved, 1=wingwall_retaining, 2=parapet_overpass, 3=deep_recessed."),
    # Materials
    "weathering": ("int", "Weathering %", 0, 0, 100, "Materials", "%", "Percentage of subbase blocks replaced with Weathering_Block."),
    "weathering_seed": ("int", "Weathering Seed", 42, 0, 99999, "Materials", "", "Deterministic seed for subbase weathering & scattered lighting."),
    # Display
    "guidance": ("int", "Show Guides & Checks", 1, 0, 1, "Display", "", "Show interactive route handle, mode color bands, station labels, and validation checks."),
}

BLOCK_CONTROLS = {
    "pavement": ("Pavement", "minecraft:basalt[axis=y]", "Materials", "Primary driving lane surface block."),
    "subbase_block": ("Subbase_Block", "minecraft:stone_bricks", "Materials", "Roadbed subbase block at y=0 (deck_y - 1)."),
    "marking_block": ("Marking_Block", "minecraft:white_concrete_powder", "Materials", "Solid edge lines and 4/4 dashed center stripes."),
    "deck_block": ("Deck_Block", "minecraft:smooth_stone", "Materials", "Bridge deck, curb shoulders, tunnel lining, and piers."),
    "bundes_verge": ("Bundes_Verge_Block", "minecraft:grass_block", "Materials", "Outer verge block for Bundesstrasse at-grade preset."),
    "autobahn_verge": ("Autobahn_Verge_Block", "minecraft:dirt", "Materials", "Outer verge and median block for Autobahn & Custom presets."),
    "weather_block": ("Weathering_Block", "minecraft:cracked_stone_bricks", "Materials", "Weathering substitute blended into subbase."),
    "wall_block": ("Wall_Block", "minecraft:stone_bricks", "Materials", "Tunnel outer shell and trench retaining wall block."),
    "corbel_block": ("Corbel_Block", "minecraft:cobblestone_stairs", "Materials", "Stair block family used for bridge overhangs, corbels, and tunnel ribs."),
    "slab_block": ("Slab_Block", "minecraft:smooth_stone_slab", "Materials", "Top-half ceiling slab family used in tunnel vaults and slab ramps."),
    "guardrail_block": ("Guardrail_Block", "minecraft:stone_brick_wall", "Materials", "Guardrail wall placed above curb stairs."),
    "curb_block": ("Curb_Block", "minecraft:stone_brick_stairs", "Materials", "Curb stair family separating driving lanes from verges."),
}

# ------------------------------------------------------------------------------
# Shared Python SOP helpers (sandbox-safe subset)
# ------------------------------------------------------------------------------
COMMON = r'''
ZONE_NAMES = {1: "AT_GRADE", 2: "EMBANKMENT", 3: "BRIDGE", 4: "TRENCH", 5: "LOW_TUNNEL", 6: "DEEP_TUNNEL"}
MODE_COLORS = {
    "AT_GRADE": "#5BD66F",
    "EMBANKMENT": "#C48F52",
    "BRIDGE": "#4DE8F0",
    "TRENCH": "#FF9F43",
    "LOW_TUNNEL": "#9F7AEA",
    "DEEP_TUNNEL": "#E05288",
}

def strip_props(blk):
    b = blk if ":" in blk else "minecraft:" + blk
    k = b.find("[")
    return b[:k] if k >= 0 else b

def norm_blk(blk):
    return blk if ":" in blk else "minecraft:" + blk

def dir_name(vx, vz):
    if vx > 0: return "east"
    if vx < 0: return "west"
    if vz > 0: return "south"
    return "north"

def left_of(d):
    if d == "north": return "west"
    if d == "west": return "south"
    if d == "south": return "east"
    return "north"

def right_of(d):
    if d == "north": return "east"
    if d == "east": return "south"
    if d == "south": return "west"
    return "north"

def opp_dir(d):
    if d == "north": return "south"
    if d == "south": return "north"
    if d == "east": return "west"
    return "east"

def corner_stair(base_id, d1, d2, half_str, is_inner):
    # is_inner=True => 3/4 tall covering d1 U d2 (Minecraft inner_* shape)
    # is_inner=False => 1/4 tall covering d1 n d2 (Minecraft outer_* shape)
    if d1 == d2 or d1 == opp_dir(d2):
        return f"{base_id}[facing={d1},half={half_str},shape=straight]"
    if left_of(d1) == d2:
        shp = "inner_left" if is_inner else "outer_left"
    else:
        shp = "inner_right" if is_inner else "outer_right"
    return f"{base_id}[facing={d1},half={half_str},shape={shp}]"

def stair_blk(base_id, facing, half_str="bottom"):
    return f"{base_id}[facing={facing},half={half_str},shape=straight]"

def put(x, y, z, blk, grp):
    geo.set(x, y, z, norm_blk(blk))
    geo.add_to_group(grp, x, y, z)

def put_safe(x, y, z, blk, grp):
    if not geo.has(x, y, z):
        geo.set(x, y, z, norm_blk(blk))
        geo.add_to_group(grp, x, y, z)

def vfill(x, y0, y1, z, blk, grp, safe=False):
    if y1 < y0: return
    nb = norm_blk(blk)
    if not safe:
        geo.fill(x, y0, z, x, y1, z, nb)
        for yy in range(y0, y1 + 1):
            geo.add_to_group(grp, x, yy, z)
    else:
        for yy in range(y0, y1 + 1):
            if not geo.has(x, yy, z):
                geo.set(x, yy, z, nb)
                geo.add_to_group(grp, x, yy, z)

def stamp_rot(src_blocks, x, y, z, dx, dz, grp, skip_existing=False):
    for u, v, w, b in src_blocks:
        wx = x + dx * u - dz * w
        wz = z + dz * u + dx * w
        wy = y + v
        if not skip_existing or not geo.has(wx, wy, wz):
            put(wx, wy, wz, b, grp)

def det_hash(x, y, z, sd):
    return hash(x, y, z, sd)

def solid_y(x, z, fallback):
    if terrain.has_data:
        h = terrain.solid_y(x, z)
        if h is not None:
            return h
    return fallback

def surf_y(x, z):
    if terrain.has_data:
        return terrain.surface_y(x, z)
    return None

def col_loaded(x, z):
    return (not terrain.has_data) or terrain.loaded(x, z)

def manual_mode_name(zm):
    return ZONE_NAMES.get(int(zm), "")

def width_for(mode_name):
    if profile == 0:
        return 13 if mode_name in ("BRIDGE", "LOW_TUNNEL", "DEEP_TUNNEL") else 17
    if profile == 4:
        return 13
    if profile == 1:
        return 20
    if profile == 2:
        return 48 + 2 * outer_shoulder
    cwy = 2 + (shoulder if shoulder > 0 else 0) + 1 + lanes * lane_width + max(0, lanes - 1) + 1
    if dual_carriageway:
        side = outer_verge + ((1 + 3) if fence else 0)
        return side * 2 + cwy * 2 + median
    side = outer_verge + (1 if fence else 0)
    return side * 2 + cwy

def build_cwy_spec(n_lanes, l_w, sh_w, sh_on_left):
    # Returns list of (kind, is_left_curb_or_marking) for one carriageway
    # kind: 'curb_l', 'curb_r', 'shoulder', 'lane', 'edge_line', 'dash_line'
    out = ["curb_l"]
    if sh_on_left and sh_w > 0:
        for _ in range(sh_w): out.append("shoulder")
    out.append("edge_line")
    for li in range(n_lanes):
        for _ in range(l_w): out.append("lane")
        if li < n_lanes - 1:
            out.append("dash_line")
    out.append("edge_line")
    if (not sh_on_left) and sh_w > 0:
        for _ in range(sh_w): out.append("shoulder")
    out.append("curb_r")
    return out

def classify_column(j, width, mode_name):
    # Returns (kind, side_sign, is_dashed)
    # kind: 'verge', 'fence', 'curb', 'shoulder', 'lane', 'edge', 'dash', 'bridge_edge', 'tunnel_curb'
    # side_sign: -1 for negative d facing (out_neg), +1 for positive d facing (out_pos)
    if profile == 0 or profile == 4:
        if width == 13:
            if j == 0: return ("tunnel_curb" if mode_name in ("LOW_TUNNEL", "DEEP_TUNNEL") else "bridge_edge", -1, False)
            if j == 12: return ("tunnel_curb" if mode_name in ("LOW_TUNNEL", "DEEP_TUNNEL") else "bridge_edge", 1, False)
            if j == 1: return ("curb", -1, False)
            if j == 11: return ("curb", 1, False)
            if j == 2 or j == 10: return ("edge", -1 if j == 2 else 1, False)
            if j == 6: return ("dash", 0, True)
            return ("lane", 0, False)
        else:
            if j <= 2 or j >= 14: return ("verge", -1 if j <= 2 else 1, False)
            if j == 3: return ("curb", -1, False)
            if j == 13: return ("curb", 1, False)
            if j == 4 or j == 12: return ("edge", -1 if j == 4 else 1, False)
            if j == 8: return ("dash", 0, True)
            return ("lane", 0, False)
    if profile == 1:
        if j <= 2 or j >= 17: return ("verge", -1 if j <= 2 else 1, False)
        if j == 3: return ("curb", -1, False)
        if j == 16: return ("curb", 1, False)
        if 4 <= j <= 6: return ("shoulder", -1, False)
        if j == 7 or j == 15: return ("edge", -1 if j == 7 else 1, False)
        if j == 11: return ("dash", 0, True)
        return ("lane", 0, False)
    if profile == 2:
        ov = 4 + outer_shoulder
        if j < ov: return ("verge", -1, False)
        if j == ov: return ("fence", -1, False)
        if j <= ov + 3: return ("verge", -1, False)
        lc = j - (ov + 4)
        if 0 <= lc < 14:
            if lc == 0: return ("curb", -1, False)
            if 1 <= lc <= 3: return ("shoulder", -1, False)
            if lc == 4 or lc == 12: return ("edge", -1 if lc == 4 else 1, False)
            if lc == 8: return ("dash", 0, True)
            if lc == 13: return ("curb", 1, False)
            return ("lane", 0, False)
        med_end = ov + 4 + 14 + 5
        if j < med_end: return ("verge", 0, False)
        rc = j - med_end
        if 0 <= rc < 14:
            if rc == 0: return ("curb", -1, False)
            if rc == 1 or rc == 9: return ("edge", -1 if rc == 1 else 1, False)
            if rc == 5: return ("dash", 0, True)
            if 10 <= rc <= 12: return ("shoulder", 1, False)
            if rc == 13: return ("curb", 1, False)
            return ("lane", 0, False)
        if j <= med_end + 14 + 2: return ("verge", 1, False)
        if j == med_end + 14 + 3: return ("fence", 1, False)
        return ("verge", 1, False)
    # Custom profile == 3
    if dual_carriageway:
        cwy_l = build_cwy_spec(lanes, lane_width, shoulder, True)
        cwy_r = build_cwy_spec(lanes, lane_width, shoulder, False)
        cw = len(cwy_l)
        side_pre = outer_verge + ((1 + 3) if fence else 0)
        if j < side_pre:
            if fence and j == outer_verge: return ("fence", -1, False)
            return ("verge", -1, False)
        if j < side_pre + cw:
            tok = cwy_l[j - side_pre]
        elif j < side_pre + cw + median:
            return ("verge", 0, False)
        elif j < side_pre + cw + median + cw:
            tok = cwy_r[j - side_pre - cw - median]
        else:
            rj = j - (side_pre + cw + median + cw)
            if fence and rj == 3: return ("fence", 1, False)
            return ("verge", 1, False)
    else:
        cwy_s = build_cwy_spec(lanes, lane_width, shoulder, True)
        cw = len(cwy_s)
        side_pre = outer_verge + (1 if fence else 0)
        if j < side_pre:
            if fence and j == outer_verge: return ("fence", -1, False)
            return ("verge", -1, False)
        if j < side_pre + cw:
            tok = cwy_s[j - side_pre]
        else:
            rj = j - (side_pre + cw)
            if fence and rj == 0: return ("fence", 1, False)
            return ("verge", 1, False)
    if tok == "curb_l": return ("curb", -1, False)
    if tok == "curb_r": return ("curb", 1, False)
    if tok == "shoulder": return ("shoulder", 0, False)
    if tok == "edge_line": return ("edge", 0, False)
    if tok == "dash_line": return ("dash", 0, True)
    return ("lane", 0, False)

def get_rows(forced_mode, fallback_zone, use_grade_step=False):
    raw = alignment.stations
    if raw:
        if forced_mode != "AUTO":
            return [(r[0], r[1], r[2], r[3], r[4], r[5], forced_mode, r[7], r[8],
                     forced_mode if r[9] != "" else "", forced_mode if r[10] != "" else "", r[11], r[12]) for r in raw]
        if fallback_zone != "" and not terrain.has_data:
            return [(r[0], r[1], r[2], r[3], r[4], r[5], fallback_zone, r[7], r[8],
                     fallback_zone if r[9] != "" else "", fallback_zone if r[10] != "" else "", r[11], r[12]) for r in raw]
        return raw
    dm = forced_mode if forced_mode != "AUTO" else (fallback_zone if fallback_zone != "" else "AT_GRADE")
    out = []
    n = max(2, int(preview_length))
    for i in range(n):
        yy = 0
        hh = False
        if use_grade_step and grade_mode == 1 and grade_1_in_N > 0:
            hh = ((i % max(1, grade_1_in_N)) >= (grade_1_in_N // 2))
        out.append((i, i, yy, 0, 1, 0, dm, hh, "", dm if i > 0 else "", dm if i < n - 1 else "", 1, 0))
    return out

def precompute_bends(rows):
    n = len(rows)
    prev_info = []
    last_b = -1000000
    last_t = 0
    for idx in range(n):
        r = rows[idx]
        t = r[11] * r[5] - r[12] * r[4]
        if t != 0:
            last_b = idx
            last_t = t
        prev_info.append((idx - last_b, last_t))
    next_info = [(1000000, 0)] * n
    nxt_b = 1000000
    nxt_t = 0
    for idx in range(n - 1, -1, -1):
        next_info[idx] = (nxt_b - idx, nxt_t)
        r = rows[idx]
        t = r[11] * r[5] - r[12] * r[4]
        if t != 0:
            nxt_b = idx
            nxt_t = t
    return prev_info, next_info

def emit_miter_cells(idx, r, d, prev_info, next_info):
    # Returns list of (wx, wz, eff_dx, eff_dz, is_corner_pivot, turn_dir)
    # Exact gap-free, overlap-free orthogonal square miter for offset d.
    x, z, dx, dz, px, pz = r[1], r[3], r[4], r[5], r[11], r[12]
    dp, tp = prev_info[idx]
    dn, tn = next_info[idx]
    turn = px * dz - pz * dx
    # Inner clip before next bend (strictly < tn*d; at == tn*d incoming owns the inner corner cell)
    if tn != 0 and tn * d > 0 and dn < tn * d:
        return []
    # Inner clip after prev bend (<= tp*d; incoming already placed the exact pivot cell)
    if tp != 0 and tp * d > 0 and 0 < dp <= tp * d:
        return []
    if turn != 0:
        if turn * d > 0:
            # Inside wedge at the bend station itself belongs to earlier/later stations
            return []
        m = -turn * d
        if m == 0:
            return [(x, z, dx, dz, False, 0)]
        cells = []
        # Arm 2: incoming direction continuing from (x - pz*d, z + px*d) up to m-1
        for t in range(m):
            cells.append((x - pz * d + px * t, z + px * d + pz * t, px, pz, False, 0))
        # Exact outer corner pivot at t == m
        cells.append((x - pz * d + px * m, z + px * d + pz * m, dx, dz, True, turn))
        # Arm 1: outgoing direction from t = m-1 back down to 0
        for t in range(m - 1, -1, -1):
            cells.append((x - dz * d - dx * t, z + dx * d - dz * t, dx, dz, False, 0))
        return cells
    # Check if this cell IS the exact inner pivot right before next bend
    if tn != 0 and tn * d > 0 and dn == tn * d:
        return [(x - dz * d, z + dx * d, dx, dz, True, tn)]
    return [(x - dz * d, z + dx * d, dx, dz, False, 0)]

def miter_cells_for_bend(x, z, dx, dz, px, pz, d):
    turn = px * dz - pz * dx
    if turn == 0 or turn * d > 0:
        return [(x - dz * d, z + dx * d, dx, dz)]
    m = -turn * d
    if m == 0:
        return [(x, z, dx, dz)]
    cells = []
    for t in range(m):
        cells.append((x - pz * d + px * t, z + px * d + pz * t, px, pz))
    cells.append((x - pz * d + px * m, z + px * d + pz * m, dx, dz))
    for t in range(m - 1, -1, -1):
        cells.append((x - dz * d - dx * t, z + dx * d - dz * t, dx, dz))
    return cells

def role_rect_emit(rects):
    # rects: list of (x0, y0, z0, x1, y1, z1, role, name)
    for x0, y0, z0, x1, y1, z1, role, rname in rects:
        if x1 < x0 or y1 < y0 or z1 < z0:
            continue
        geo.role_box(x0, y0, z0, x1, y1, z1, role, rname)

def merge_role_strips(strips):
    # strips: list of (i_ax, fixed_lo, fixed_hi, y0, y1, dx, dz, ox, oz, role, name)
    # Emits compact geo.role_box calls for straight runs with identical cross-section bounds
    out = []
    cur = None
    for st in strips:
        if cur is not None:
            if (cur[5] == st[5] and cur[6] == st[6] and cur[3] == st[3] and cur[4] == st[4]
                and cur[1] == st[1] and cur[2] == st[2] and cur[9] == st[9] and cur[10] == st[10]
                and st[7] == cur[11] + cur[5] and st[8] == cur[12] + cur[6]):
                cur = (cur[0], cur[1], cur[2], cur[3], cur[4], cur[5], cur[6], cur[7], cur[8], cur[9], cur[10], st[7], st[8])
                continue
            out.append(cur)
        cur = (st[0], st[1], st[2], st[3], st[4], st[5], st[6], st[7], st[8], st[9], st[10], st[7], st[8])
    if cur is not None:
        out.append(cur)
    for it in out:
        d_lo, d_hi, y0, y1, dx, dz, sx, sz, role, rname, ex, ez = it[1], it[2], it[3], it[4], it[5], it[6], it[7], it[8], it[9], it[10], it[11], it[12]
        ax0, az0 = sx - dz * d_lo, sz + dx * d_lo
        ax1, az1 = sx - dz * d_hi, sz + dx * d_hi
        bx0, bz0 = ex - dz * d_lo, ez + dx * d_lo
        bx1, bz1 = ex - dz * d_hi, ez + dx * d_hi
        geo.role_box(min(ax0, ax1, bx0, bx1), y0, min(az0, az1, bz0, bz1),
                     max(ax0, ax1, bx0, bx1), y1, max(az0, az1, bz0, bz1), role, rname)
'''

# ------------------------------------------------------------------------------
# Stage 1: Roadway
# ------------------------------------------------------------------------------
ROADWAY = r'''
rows = get_rows(FORCE_MODE, manual_mode_name(zone_mode), True)
custom = geo2.blocks()
prev_info, next_info = precompute_bends(rows)
curb_id = strip_props(curb_block)
corbel_id = strip_props(corbel_block)
slab_id = strip_props(slab_block)
sub_id = norm_blk(subbase_block)
weath_id = norm_blk(weather_block)
mark_id = norm_blk(marking_block)
deck_id = norm_blk(deck_block)
pave_id = norm_blk(pavement)
guard_id = norm_blk(guardrail_block)
bverge_id = norm_blk(bundes_verge)
averge_id = norm_blk(autobahn_verge)

if guidance and len(rows) > 0:
    if curve1 is not None:
        handles.curve("route", curve=curve1, parameter="Highway_Route", spline_type="orthogonal", snap=1,
                      label="Highway Route", tooltip="Edit control points orthogonally; Tab enters spline edit mode.")
    r0 = rows[0]
    if not terrain.has_data or not col_loaded(r0[1], r0[3]):
        validation.warning("terrain_unloaded", "Terrain profile not loaded",
                           "Using fallback Floor Y / Trench_Depth / Zone_Mode. Refresh Terrain with route chunks loaded.")
    if any([rw[7] for rw in rows]):
        validation.warning("grade_slab", "Slab ramp fallback active",
                           "Basalt and white concrete powder have no slab equivalents; curbs/edges use top slabs.")
    # Mode color bands & station labels
    run_pts = []
    run_m = None
    last_bend_idx = -100000
    for idx, rw in enumerate(rows):
        ii, xx, yy, zz, dx, dz, mm, hh, st, pm, nm, px, pz = rw
        if run_m is None:
            run_m = mm
            run_pts = [(xx, yy + 3, zz)]
        elif mm != run_m:
            if len(run_pts) >= 2:
                guides.line(run_pts, id=f"band_{idx}", color=MODE_COLORS[run_m], width=2)
            run_m = mm
            run_pts = [(xx, yy + 3, zz)]
        else:
            if idx == len(rows) - 1 or (px != dx or pz != dz) or ii % 8 == 0:
                run_pts.append((xx, yy + 3, zz))
        if ii % 32 == 0 or idx == len(rows) - 1:
            guides.label((xx, yy + 4, zz), f"{ii // 100}+{ii % 100:02d} {mm}", id=f"sta_{ii}", color=MODE_COLORS[mm])
        if idx > 0:
            py = rows[idx - 1][2]
            if yy != py and grade_1_in_N > 1:
                run_len = 1
                kk = idx - 1
                while kk > 0 and rows[kk - 1][2] == py:
                    run_len += 1
                    kk -= 1
                if run_len < grade_1_in_N and idx < len(rows):
                    validation.warning(f"grade_{ii}", f"Steep grade at station {ii}",
                                       f"Elevation stepped after {run_len} block(s); target is 1 in {grade_1_in_N}.",
                                       position=(xx, yy + 1, zz))
        if (px != dx or pz != dz):
            w_chk = width_for(mm)
            if ii - last_bend_idx < w_chk:
                validation.warning(f"tight_{ii}", f"Tight 90 deg corner at station {ii}",
                                   f"Spacing ({ii - last_bend_idx}) is less than road width ({w_chk}).",
                                   position=(xx, yy + 1, zz))
            last_bend_idx = ii
    if run_m is not None and len(run_pts) >= 2:
        guides.line(run_pts, id="band_end", color=MODE_COLORS[run_m], width=2)

for idx, rw in enumerate(rows):
    ii, x, y, z, dx, dz, m, half, style, prev_m, nxt_m, px, pz = rw
    width = width_for(m)
    left = -(width // 2)
    right = left + width - 1
    in_tunnel = m in ("LOW_TUNNEL", "DEEP_TUNNEL")
    on_bridge = m == "BRIDGE"
    is_step = False
    if incline_posts:
        if idx > 0 and rows[idx - 1][2] != y: is_step = True
        if idx + 1 < len(rows) and rows[idx + 1][2] != y: is_step = True
    verge_blk = bverge_id if (profile == 0 or profile == 4) else averge_id
    dashed_on = (ii % 8) < 4
    fence_post = (ii % 8) == 0
    for d in range(left, right + 1):
        j = d - left
        kind, ssign, _ = classify_column(j, width, m)
        cells = emit_miter_cells(idx, rw, d, prev_info, next_info)
        if not cells:
            continue
        for u, v, edx, edz, is_piv, turn in cells:
            # Determine outward/inward stair facings matching cell travel direction
            neg_out = dir_name(edz, -edx)
            pos_out = dir_name(-edz, edx)
            out_dir = neg_out if ssign <= 0 else pos_out
            in_dir = opp_dir(out_dir)
            # Subbase / Bridge Deck layer at y - 1
            if on_bridge:
                if kind == "bridge_edge":
                    if is_piv:
                        if d < 0:
                            p_in = opp_dir(dir_name(pz, -px))
                            c_in = opp_dir(dir_name(edz, -edx))
                        else:
                            p_in = opp_dir(dir_name(-pz, px))
                            c_in = opp_dir(dir_name(-edz, edx))
                        base_blk = corner_stair(corbel_id, c_in, p_in, "top", turn * d > 0)
                    elif half:
                        base_blk = f"{slab_id}[type=top]"
                    else:
                        base_blk = stair_blk(corbel_id, in_dir, "top")
                else:
                    base_blk = deck_id
                put(u, y - 1, v, base_blk, "Bridge/Deck")
            else:
                if weathering > 0 and int(det_hash(u, y - 1, v, weathering_seed) * 100) < weathering:
                    base_blk = weath_id
                else:
                    base_blk = sub_id
                put(u, y - 1, v, base_blk, "Roadway/Subbase")

            # Road surface layer at y
            if kind == "verge":
                put(u, y, v, verge_blk, "Roadway/Surface")
            elif kind == "fence":
                if fence and not in_tunnel:
                    put(u, y, v, deck_id if fence_post else verge_blk, "Roadway/Surface")
                    top_blk = deck_id if fence_post else "minecraft:iron_bars"
                    vfill(u, y + 1, y + 2, v, top_blk, "Roadway/Fence")
                else:
                    put(u, y, v, verge_blk, "Roadway/Surface")
            elif kind in ("bridge_edge", "tunnel_curb"):
                put(u, y, v, deck_id, "Roadway/Surface")
                if kind == "tunnel_curb" and lights == 1 and (ii % 8 == 0 or ii % 8 == 4):
                    put(u, y + 1, v, "minecraft:torch", "Roadway/Lighting")
            elif kind == "curb":
                if half:
                    put(u, y, v, "minecraft:stone_brick_slab[type=top]", "Roadway/Curbs")
                elif is_piv:
                    if ssign < 0:
                        p_out = dir_name(pz, -px)
                        c_out = dir_name(edz, -edx)
                    else:
                        p_out = dir_name(-pz, px)
                        c_out = dir_name(-edz, edx)
                    # Outer bend wraps verge (3/4 tall inner); inner bend juts into road (1/4 tall outer)
                    put(u, y, v, corner_stair(curb_id, c_out, p_out, "bottom", turn * d < 0), "Roadway/Curbs")
                else:
                    put(u, y, v, stair_blk(curb_id, out_dir, "bottom"), "Roadway/Curbs")
                if not in_tunnel:
                    put(u, y + 1, v, guard_id, "Roadway/Guardrails")
                    if is_step:
                        put(u, y + 2, v, guard_id, "Roadway/Guardrails")
            elif kind == "edge":
                put(u, y, v, mark_id, "Roadway/Markings")
            elif kind == "dash":
                if dashed_on:
                    put(u, y, v, mark_id, "Roadway/Markings")
                else:
                    put(u, y, v, pave_id, "Roadway/Surface")
            else:
                # 'lane' or 'shoulder'
                put(u, y, v, pave_id, "Roadway/Surface")

            # Periodic or scattered torches (matching surface_b / surface_a / bridge_B / segment_01 / 1x_b / 2x_b)
            if lights > 0 and not in_tunnel:
                place_lamp = False
                if lights == 1:
                    if kind == "edge" and (ii % 4 == 0):
                        place_lamp = True
                else:
                    # Scattered deterministic rhythm on edge markings and outer verges (avoiding guardrails & fences)
                    if (kind == "edge" or (kind == "verge" and abs(d) >= (width // 2) - 2)):
                        hv = det_hash(u, y + 1, v, weathering_seed + 137)
                        if hv < (0.20 if kind == "edge" else 0.14):
                            place_lamp = True
                if place_lamp and not geo.has(u, y + 1, v):
                    put(u, y + 1, v, "minecraft:torch", "Roadway/Lighting")

    if custom:
        stamp_rot(custom, x, y + 1, z, dx, dz, "Roadway/Overlay")
'''

# ------------------------------------------------------------------------------
# Stage 2: Trench & Embankment Earthworks
# ------------------------------------------------------------------------------
TRENCH = r'''
rows = get_rows(FORCE_MODE, manual_mode_name(zone_mode), False)
prev_info, next_info = precompute_bends(rows)
wall_id = norm_blk(wall_block)
trim_id = norm_blk(deck_block)
drain_id = norm_blk(deck_block)
corbel_id = strip_props(corbel_block)

# Collect straight runs to emit compact geo.role_box volumes (~30 boxes for uniform straight trench!)
dig_strips = []
clr_strips = []
pro_strips = []
fil_strips = []
seen_trench_cols = {}

for idx, rw in enumerate(rows):
    ii, x, y, z, dx, dz, m, half, style, prev_m, nxt_m, px, pz = rw
    if m not in ("TRENCH", "EMBANKMENT", "AT_GRADE"):
        continue
    width = width_for(m)
    if m == "TRENCH":
        if profile == 0 or profile == 4:
            floor_w = (19 if width == 17 else width) + 2 * extra_margin
        else:
            floor_w = width + 2 * extra_margin
    else:
        floor_w = width + 2 * extra_margin
    lower = -(floor_w // 2)
    upper = lower + floor_w - 1
    drain_half = 6 if (profile == 0 or profile == 4) and floor_w >= 15 else max(0, (floor_w // 2) - 3)
    turn = px * dz - pz * dx
    if m == "AT_GRADE":
        # Compact protect strip directly beneath roadbed and clear above if terrain has foliage
        if emit_protect:
            pro_strips.append((ii, lower, upper, y - 2, y - 2, dx, dz, x, z, "PROTECT", "Earthworks/PROTECT"))
        if terrain.has_data:
            for d in range(lower, upper + 1):
                cells = emit_miter_cells(idx, rw, d, prev_info, next_info)
                for u, v, edx, edz, _, _ in cells:
                    if not col_loaded(u, v): continue
                    g = solid_y(u, v, y - 1)
                    tp = surf_y(u, v)
                    if g >= y:
                        dig_strips.append((ii, d, d, y, g, dx, dz, x, z, "DIG", "Earthworks/DIG"))
                    if emit_clear and tp is not None and tp > g and tp >= y:
                        clr_strips.append((ii, d, d, max(y, g + 1), tp, dx, dz, x, z, "CLEAR", "Earthworks/CLEAR"))
        continue

    if m == "EMBANKMENT":
        max_out = 24 if terrain.has_data else max(4, backing + 6)
        is_abut = (prev_m == "BRIDGE" or nxt_m == "BRIDGE")
        for d in range(lower - max_out, upper + max_out + 1):
            outside = max(0, lower - d, d - upper)
            cells = emit_miter_cells(idx, rw, d, prev_info, next_info)
            if not cells: continue
            for u, v, edx, edz, _, _ in cells:
                if not col_loaded(u, v): continue
                fb = y - max(6, backing + 3)
                g = solid_y(u, v, fb)
                crest = y - 2 - (outside // max(1, slope_run))
                if crest <= g:
                    continue
                if outside == 0 and is_abut:
                    # Solid smooth_stone abutment backing right next to bridge transition
                    vfill(u, g + 1, crest, v, trim_id, "Bridge/Abutments", safe=True)
                    fil_strips.append((ii, d, d, g + 1, crest, dx, dz, x, z, "FILL", "Earthworks/FILL"))
                else:
                    if outside > 0:
                        top_s = crest
                        if top_s > g:
                            put_safe(u, top_s, v, "minecraft:coarse_dirt", "Embankment/Surface")
                            if backing > 0 and top_s - 1 >= g + 1:
                                vfill(u, max(g + 1, top_s - backing), top_s - 1, v, wall_id, "Embankment/Backing", safe=True)
                    else:
                        if backing > 0:
                            vfill(u, max(g + 1, crest - backing + 1), crest, v, wall_id, "Embankment/Backing", safe=True)
                    geo.role_box(u, g + 1, v, u, crest, v, "FILL", "Earthworks/FILL")
                if emit_protect and outside == 0:
                    pro_strips.append((ii, d, d, g, g, dx, dz, x, z, "PROTECT", "Earthworks/PROTECT"))
        continue

    # m == "TRENCH"
    if not terrain.has_data:
        depth = max(1, int(trench_depth))
        if turn != 0:
            # Fill outer corner miter wedge with DIG boxes so 90 deg bends never leave un-dug rock
            max_flare = 0 if vented else max(0, (depth - 1) * max(1, int(slope_run)))
            for d in range(lower - max_flare, upper + max_flare + 1):
                outside = max(0, lower - d, d - upper)
                y_bot = (y - 2 if (drain and abs(d) <= drain_half) else y - 1) if outside == 0 else y - 1 + ((outside + max(1, int(slope_run)) - 1) // max(1, int(slope_run)))
                if y_bot > y - 1 + depth:
                    continue
                for u, v, _, _, _, _ in emit_miter_cells(idx, rw, d, prev_info, next_info):
                    geo.role_box(u, y_bot, v, u, y - 1 + depth, v, "DIG", "Earthworks/DIG")
        elif drain:
            dlo = -drain_half
            dhi = drain_half
            dig_strips.append((ii, dlo, dhi, y - 2, y - 1 + depth, dx, dz, x, z, "DIG", "Earthworks/DIG"))
            if lower < dlo:
                dig_strips.append((ii, lower, dlo - 1, y - 1, y - 1 + depth, dx, dz, x, z, "DIG", "Earthworks/DIG"))
            if upper > dhi:
                dig_strips.append((ii, dhi + 1, upper, y - 1, y - 1 + depth, dx, dz, x, z, "DIG", "Earthworks/DIG"))
        else:
            dig_strips.append((ii, lower, upper, y - 1, y - 1 + depth, dx, dz, x, z, "DIG", "Earthworks/DIG"))
        if not vented and turn == 0:
            sr = max(1, int(slope_run))
            for k in range(1, depth):
                f_off = k * sr
                y_bot = y - 1 + k
                if y_bot > y - 1 + depth:
                    break
                # Exact symmetric flare on BOTH sides (fixes autobahn_trench_a y=13 asymmetry!)
                dig_strips.append((ii, lower - f_off, lower - f_off + sr - 1, y_bot, y - 1 + depth, dx, dz, x, z, "DIG", "Earthworks/DIG"))
                dig_strips.append((ii, upper + f_off - sr + 1, upper + f_off, y_bot, y - 1 + depth, dx, dz, x, z, "DIG", "Earthworks/DIG"))
        if emit_protect:
            pro_strips.append((ii, lower, upper, y - 2 - (1 if drain else 0), y - 2 - (1 if drain else 0), dx, dz, x, z, "PROTECT", "Earthworks/PROTECT"))
        # Optional drainage lining block & vented retaining walls
        if drain:
            for d in range(-drain_half, drain_half + 1):
                for u, v, edx, edz, _, _ in emit_miter_cells(idx, rw, d, prev_info, next_info):
                    put_safe(u, y - 2, v, drain_id, "Trench/Drainage")
        if vented:
            wall_h = min(depth, 10)
            for sgn, wd in ((-1, lower), (1, upper)):
                for u, v, edx, edz, is_piv, trn in emit_miter_cells(idx, rw, wd, prev_info, next_info):
                    out_d = dir_name(edz, -edx) if sgn < 0 else dir_name(-edz, edx)
                    in_d = opp_dir(out_d)
                    ux_in, vz_in = (-sgn) * (-edz), (-sgn) * edx
                    ux_out, vz_out = sgn * (-edz), sgn * edx
                    is_rib = (ii % 8 == 0)
                    # Matches tunnel_trench_low_var_01_a (8x11x15): walls y..y+6, ledge y+3, overhang y+7..y+8, rail y+9
                    vfill(u, y, y + 6, v, wall_id, "Trench/Walls", safe=True)
                    if is_rib:
                        vfill(u + ux_in, y, y + 2, v + vz_in, trim_id, "Trench/Walls", safe=True)
                        put_safe(u + ux_in, y + 3, v + vz_in, trim_id, "Trench/Walls")
                        put_safe(u + ux_in * 2, y + 3, v + vz_in * 2, trim_id, "Trench/Walls")
                        put_safe(u + ux_in * 2, y + 4, v + vz_in * 2, "minecraft:torch", "Roadway/Lighting")
                        vfill(u + ux_in, y + 5, y + 6, v + vz_in, trim_id, "Trench/Walls", safe=True)
                    else:
                        put_safe(u + ux_in, y + 3, v + vz_in, trim_id, "Trench/Walls")
                        if ii % 8 in (1, 7):
                            put_safe(u + ux_in * 2, y + 3, v + vz_in * 2, trim_id, "Trench/Walls")
                        if ii % 8 == 4:
                            put_safe(u + ux_in, y + 4, v + vz_in, "minecraft:torch", "Roadway/Lighting")
                        put_safe(u + ux_in, y + 6, v + vz_in, stair_blk(corbel_id, out_d, "top"), "Trench/Walls")
                    # Overhanging parapet y+7..y+8
                    vfill(u, y + 7, y + 8, v, trim_id, "Trench/Walls", safe=True)
                    vfill(u + ux_in, y + 7, y + 8, v + vz_in, trim_id, "Trench/Walls", safe=True)
                    if is_rib:
                        vfill(u + ux_in * 2, y + 7, y + 8, v + vz_in * 2, trim_id, "Trench/Walls", safe=True)
                        put_safe(u, y + 9, v, trim_id, "Trench/Walls")
                        put_safe(u + ux_in, y + 9, v + vz_in, trim_id, "Trench/Walls")
                    else:
                        put_safe(u + ux_in, y + 9, v + vz_in, "minecraft:iron_bars", "Roadway/Fence")
        elif width == 17 or True:
            # Low concrete curb wall at trench toe
            for wd in (lower, upper):
                for u, v, _, _, _, _ in emit_miter_cells(idx, rw, wd, prev_info, next_info):
                    vfill(u, y, y + 1, v, wall_id, "Trench/Walls", safe=True)
    else:
        # Terrain-aware flared trench clipped to terrain.solid_y
        max_out = 24 if not vented else 0
        sr = max(1, int(slope_run))
        for d in range(lower - max_out, upper + max_out + 1):
            outside = max(0, lower - d, d - upper)
            cells = emit_miter_cells(idx, rw, d, prev_info, next_info)
            if not cells: continue
            for u, v, edx, edz, _, _ in cells:
                if not col_loaded(u, v): continue
                g = solid_y(u, v, y + int(trench_depth))
                tp = surf_y(u, v)
                bottom = y - 1 if outside == 0 else y + (outside - 1) // sr
                if drain and abs(d) <= drain_half:
                    bottom = y - 2
                    put_safe(u, bottom, v, drain_id, "Trench/Drainage")
                if g >= bottom:
                    geo.role_box(u, bottom, v, u, g, v, "DIG", "Earthworks/DIG")
                if emit_clear and tp is not None and tp > g and tp >= bottom:
                    geo.role_box(u, max(bottom, g + 1), v, u, tp, v, "CLEAR", "Earthworks/CLEAR")
                if emit_protect and outside == 0:
                    geo.role_box(u, bottom - 1, v, u, bottom - 1, v, "PROTECT", "Earthworks/PROTECT")
                if d == lower or d == upper:
                    if vented:
                        sgn = -1 if d == lower else 1
                        out_d = dir_name(edz, -edx) if sgn < 0 else dir_name(-edz, edx)
                        ux_in, vz_in = (-sgn) * (-edz), (-sgn) * edx
                        top_w = max(y + 1, min(g, y + 9))
                        is_rib = (ii % 8 == 0)
                        vfill(u, y, min(top_w, y + 6), v, wall_id, "Trench/Walls", safe=True)
                        if top_w >= y + 3:
                            put_safe(u + ux_in, y + 3, v + vz_in, trim_id, "Trench/Walls")
                        if is_rib and top_w >= y + 6:
                            vfill(u + ux_in, y, y + 2, v + vz_in, trim_id, "Trench/Walls", safe=True)
                            vfill(u + ux_in, y + 5, y + 6, v + vz_in, trim_id, "Trench/Walls", safe=True)
                        elif top_w >= y + 6:
                            put_safe(u + ux_in, y + 6, v + vz_in, stair_blk(corbel_id, out_d, "top"), "Trench/Walls")
                        if top_w >= y + 7:
                            vfill(u, y + 7, min(top_w, y + 8), v, trim_id, "Trench/Walls", safe=True)
                            vfill(u + ux_in, y + 7, min(top_w, y + 8), v + vz_in, trim_id, "Trench/Walls", safe=True)
                        if top_w >= y + 9:
                            put_safe(u + ux_in, y + 9, v + vz_in, trim_id if is_rib else "minecraft:iron_bars",
                                     "Trench/Walls" if is_rib else "Roadway/Fence")
                    else:
                        vfill(u, y, min(y + 1, max(y, g)), v, wall_id, "Trench/Walls", safe=True)

merge_role_strips(dig_strips)
merge_role_strips(clr_strips)
merge_role_strips(pro_strips)
merge_role_strips(fil_strips)
geo.compact_roles()
'''

# ------------------------------------------------------------------------------
# Stage 3: Tunnels & 4 Parametric Portals
# ------------------------------------------------------------------------------
TUNNEL = r'''
rows = get_rows(FORCE_MODE, manual_mode_name(zone_mode), False)
custom = geo2.blocks()
prev_info, next_info = precompute_bends(rows)
wall_id = norm_blk(wall_block)
lining_id = norm_blk(deck_block)
slab_id = strip_props(slab_block)
corbel_id = strip_props(corbel_block)

dig_strips = []
clr_strips = []

def emit_portal(x, y, z, dx, dz, outward, left, right, vaulted, variant):
    # Builds one of the 4 reference portals extending outward along (outward*dx, outward*dz)
    # 0=overhang_curved (portal_low_var_01_a)
    # 1=wingwall_retaining (portal_low_var_02_a)
    # 2=parapet_overpass (portal_low_var_03_a)
    # 3=deep_recessed (portal_deep_a)
    odx, odz = outward * dx, outward * dz
    oface = dir_name(odx, odz)
    if variant == 0:
        w_lo, w_hi = left - 1, right + 1
        span = w_hi - w_lo
        for t in range(1, 8):
            bx, bz = x + odx * t, z + odz * t
            inset = max(0, (t - 1) // 2)
            for d in range(w_lo, w_hi + 1):
                ux, vz = bx - dz * d, bz + dx * d
                dist_edge = min(d - w_lo, w_hi - d)
                if dist_edge == 0 and t == 1:
                    vfill(ux, y, y + 6, vz, lining_id, "Tunnel/Portals", safe=True)
                if dist_edge >= inset:
                    out_d = dir_name(dz, -dx) if d < 0 else dir_name(-dz, dx)
                    if dist_edge == inset and t >= 2:
                        put(ux, y + 7, vz, stair_blk(corbel_id, out_d if dist_edge < span // 2 else opp_dir(oface), "top"), "Tunnel/Portals")
                    else:
                        put(ux, y + 7, vz, lining_id, "Tunnel/Portals")
                    if dist_edge >= inset + 1 and t <= 6:
                        put(ux, y + 8, vz, lining_id, "Tunnel/Portals")
    elif variant == 1:
        for t in (1, 2):
            bx, bz = x + odx * t, z + odz * t
            for d in range(left - 2, right + 3):
                ux, vz = bx - dz * d, bz + dx * d
                if d <= left - 1 or d >= right + 1:
                    vfill(ux, y, y + 6, vz, lining_id if t == 2 else wall_id, "Tunnel/Portals", safe=True)
                put(ux, y + 7, vz, lining_id, "Tunnel/Portals")
                put(ux, y + 8, vz, lining_id, "Tunnel/Portals")
        for sgn, edge_d in ((-1, left - 1), (1, right + 1)):
            for step in range(8):
                top_h = y + 7 - step
                if top_h < y: break
                for sub_t in (0, 1):
                    t = 3 + step * 2 + sub_t
                    ux, vz = x + odx * t - dz * edge_d, z + odz * t + dx * edge_d
                    vfill(ux, y, top_h, vz, wall_id, "Tunnel/Portals", safe=True)
                    put(ux, top_h + 1, vz, lining_id, "Tunnel/Portals")
                    bx2, bz2 = ux - dz * sgn, vz + dx * sgn
                    vfill(bx2, y, max(y, top_h - 1), bz2, lining_id, "Tunnel/Portals", safe=True)
    elif variant == 2:
        # Overpass parapet portal with curved smooth_stone parapet + iron_bars safety rail
        w_lo, w_hi = left - 1, right + 1
        for t in range(1, 9):
            bx, bz = x + odx * t, z + odz * t
            curve_in = max(0, (t - 4))
            for d in range(w_lo, w_hi + 1):
                ux, vz = bx - dz * d, bz + dx * d
                edge = min(d - w_lo, w_hi - d)
                if t <= 2:
                    if edge == 0:
                        vfill(ux, y, y + 6, vz, wall_id, "Tunnel/Portals", safe=True)
                    put(ux, y + 7, vz, lining_id, "Tunnel/Portals")
                    put(ux, y + 8, vz, lining_id, "Tunnel/Portals")
                if edge <= 1 or t <= 2:
                    put(ux, y + 7, vz, lining_id, "Tunnel/Portals")
                    put(ux, y + 8, vz, lining_id, "Tunnel/Portals")
                if edge == 1 + (curve_in // 2) and t <= 8:
                    put(ux, y + 9, vz, "minecraft:iron_bars", "Roadway/Fence")
                elif t == 2 and edge <= 1:
                    put(ux, y + 9, vz, lining_id, "Tunnel/Portals")
    else:
        # 3 = deep_recessed (portal_deep_a): stepped receding vaulted arch mouth + torch niches + slab crown
        w_lo, w_hi = left - 1, right + 1
        for t in range(1, 15):
            bx, bz = x + odx * t, z + odz * t
            tier = t // 2
            top_wall = max(y, y + 6 - tier // 2)
            for sgn, wd in ((-1, w_lo), (1, w_hi)):
                ux, vz = bx - dz * wd, bz + dx * wd
                vfill(ux, y, top_wall, vz, lining_id, "Tunnel/Portals", safe=True)
                if t % 4 == 2 and top_wall >= y + 2:
                    put_safe(ux + dz * sgn, y + 2, vz - dx * sgn, "minecraft:torch", "Roadway/Lighting")
                # Stepped outer shoulder cheek
                ox, oz = ux - dz * sgn, vz + dx * sgn
                if top_wall >= y + 1:
                    vfill(ox, y, max(y, top_wall - 1), oz, lining_id, "Tunnel/Portals", safe=True)
            if t <= 3:
                for d in range(w_lo + 1, w_hi):
                    ux, vz = bx - dz * d, bz + dx * d
                    edge = min(d - w_lo, w_hi - d)
                    if t == 1:
                        put(ux, y + 8, vz, lining_id, "Tunnel/Portals")
                        if edge >= 4:
                            put(ux, y + 9, vz, f"{slab_id}[type=bottom]", "Tunnel/Portals")
                    elif edge >= 5:
                        put(ux, y + 8, vz, lining_id, "Tunnel/Portals")
                        put(ux, y + 9, vz, f"{slab_id}[type=bottom]", "Tunnel/Portals")

for idx, rw in enumerate(rows):
    ii, x, y, z, dx, dz, m, half, style, prev_m, nxt_m, px, pz = rw
    if m not in ("LOW_TUNNEL", "DEEP_TUNNEL"):
        continue
    vaulted = (m == "DEEP_TUNNEL") or (int(deep) == 1)
    width = width_for(m)
    left = -(width // 2)
    right = left + width - 1
    is_enter = (prev_m not in ("LOW_TUNNEL", "DEEP_TUNNEL")) if FORCE_MODE == "AUTO" else (idx == 0)
    is_exit = (nxt_m not in ("LOW_TUNNEL", "DEEP_TUNNEL")) if FORCE_MODE == "AUTO" else (idx == len(rows) - 1)
    variant = int(style) if style in ("0", "1", "2", "3") else int(portal)
    if vaulted and style not in ("0", "1", "2", "3") and int(portal) == 0 and FORCE_MODE == "AUTO":
        variant = 3

    if is_enter:
        if custom:
            stamp_rot(custom, x, y, z, dx, dz, "Tunnel/Portals")
        else:
            emit_portal(x, y, z, dx, dz, -1, left, right, vaulted, variant)
    if is_exit:
        if custom:
            stamp_rot(custom, x, y, z, -dx, -dz, "Tunnel/Portals")
        else:
            emit_portal(x, y, z, dx, dz, 1, left, right, vaulted, variant)

    # Twin-bore center divider wall for dual-carriageway Autobahn 2x
    wall_ds = [left - 1, right + 1]
    if twin and (profile == 2 or (profile == 3 and dual_carriageway)):
        wall_ds = [left - 1, 0, right + 1]
    is_rib = (ii % 8 == 7)

    # Build bores between consecutive wall_ds
    for bi in range(len(wall_ds) - 1):
        b_lo = wall_ds[bi]
        b_hi = wall_ds[bi + 1]
        for d in range(b_lo, b_hi + 1):
            cells = emit_miter_cells(idx, rw, d, prev_info, next_info)
            if not cells: continue
            edge = min(d - b_lo, b_hi - d)
            if vaulted:
                # Exact tunnel_deep_a (8x10x17) vaulted arch scaled to bore width
                if edge == 0:
                    roof_y = y + 4
                elif edge == 1:
                    roof_y = y + 6
                elif edge <= 4:
                    roof_y = y + 7
                else:
                    roof_y = y + 8
                dig_strips.append((ii, d, d, y - 1, roof_y, dx, dz, x, z, "DIG", "Earthworks/DIG"))
                for u, v, edx, edz, _, _ in cells:
                    out_d = dir_name(edz, -edx) if (d - b_lo) <= (b_hi - d) else dir_name(-edz, edx)
                    if edge == 0:
                        vfill(u, y, y + 4, v, lining_id, "Tunnel/Shell", safe=True)
                    elif edge == 1:
                        put(u, y + 4, v, stair_blk(corbel_id, out_d, "top"), "Tunnel/Shell")
                        vfill(u, y + 5, y + 6, v, lining_id, "Tunnel/Shell", safe=True)
                    elif edge == 2:
                        put(u, y + 6, v, stair_blk(corbel_id, out_d, "top"), "Tunnel/Shell")
                        put(u, y + 7, v, lining_id, "Tunnel/Shell")
                    elif edge in (3, 4):
                        put(u, y + 7, v, lining_id, "Tunnel/Shell")
                    elif edge == 5:
                        put(u, y + 7, v, stair_blk(corbel_id, out_d, "top"), "Tunnel/Shell")
                        put(u, y + 8, v, lining_id, "Tunnel/Shell")
                    else:
                        put(u, y + 7, v, f"{slab_id}[type=top]", "Tunnel/Shell")
                        put(u, y + 8, v, lining_id, "Tunnel/Shell")
            else:
                # Exact tunnel_low_a (9x8x15) box tunnel + periodic rib arches every 8 blocks
                dig_strips.append((ii, d, d, y - 1, y + 7, dx, dz, x, z, "DIG", "Earthworks/DIG"))
                for u, v, edx, edz, _, _ in cells:
                    out_d = dir_name(edz, -edx) if (d - b_lo) <= (b_hi - d) else dir_name(-edz, edx)
                    if edge == 0:
                        vfill(u, y, y + 6, v, wall_id, "Tunnel/Shell", safe=True)
                        put(u, y + 7, v, lining_id, "Tunnel/Shell")
                    elif is_rib:
                        if edge == 1:
                            # Start pilaster at y+1 so zero overlap with roadway's smooth_stone curb at y!
                            vfill(u, y + 1, y + 6, v, lining_id, "Tunnel/Ribs", safe=True)
                        elif edge == 2:
                            put(u, y + 5, v, stair_blk(corbel_id, out_d, "top"), "Tunnel/Ribs")
                            put(u, y + 6, v, lining_id, "Tunnel/Ribs")
                        elif edge == 3:
                            put(u, y + 6, v, lining_id, "Tunnel/Ribs")
                        elif edge == 4:
                            put(u, y + 6, v, stair_blk(corbel_id, out_d, "top"), "Tunnel/Ribs")
                        else:
                            put(u, y + 6, v, f"{slab_id}[type=top]", "Tunnel/Ribs")
                        put(u, y + 7, v, lining_id, "Tunnel/Shell")
                    else:
                        if edge == 1:
                            put(u, y + 6, v, stair_blk(corbel_id, out_d, "top"), "Tunnel/Shell")
                        elif edge in (2, 3):
                            put(u, y + 6, v, f"{slab_id}[type=top]", "Tunnel/Shell")
                        put(u, y + 7, v, lining_id, "Tunnel/Shell")

merge_role_strips(dig_strips)
merge_role_strips(clr_strips)
geo.compact_roles()
'''

# ------------------------------------------------------------------------------
# Stage 4: Bridge Deck (standalone) & Exact H_FRAME / Y_FRAME / LARGE_Y Piers
# ------------------------------------------------------------------------------
BRIDGE = r'''
rows = get_rows(FORCE_MODE, manual_mode_name(zone_mode), False)
custom = geo2.blocks()
prev_info, next_info = precompute_bends(rows)
pier_id = norm_blk(deck_block)
corbel_id = strip_props(corbel_block)
curb_id = strip_props(curb_block)
guard_id = norm_blk(guardrail_block)
mark_id = norm_blk(marking_block)
pave_id = norm_blk(pavement)

# Pre-index Support_Floor (geo1) max Y per (x, z) column
support_floor_map = {}
if geo1.count() > 0:
    for fx, fy, fz, _ in geo1.blocks():
        key = (fx, fz)
        if key not in support_floor_map or fy > support_floor_map[key]:
            support_floor_map[key] = fy

def pier_stop_y(u, v, top_y):
    # Priority: loaded terrain.solid_y (reaches underwater riverbeds) -> Support_Floor -> floor_y
    if terrain.has_data and terrain.loaded(u, v):
        sh = terrain.solid_y(u, v)
        if sh is not None:
            return sh
    key = (u, v)
    if key in support_floor_map:
        return support_floor_map[key]
    return int(floor_y)

def emit_footing(u, stop_y, top_y, v, dx, dz):
    if not footings: return
    base_y = stop_y + 1
    h_tot = top_y - base_y + 1
    if h_tot < 2: return
    layers = 2 if h_tot >= 8 else 1
    for fy in range(base_y, min(top_y, base_y + layers)):
        for ox, oz in ((dx, dz), (-dx, -dz), (-dz, dx), (dz, -dx)):
            put_safe(u + ox, fy, v + oz, pier_id, "Bridge/Footings")
    if emit_protect:
        geo.role_box(u - 1, stop_y, v - 1, u + 1, stop_y, v + 1, "PROTECT", "Earthworks/PROTECT")

def place_h_frame(x, y, z, dx, dz, width):
    # Exact collum-H_01 (3x19x11) scaled cleanly to any bridge deck width
    top = y - 2
    half_span = max(5, (width - 2) // 2)
    span_lo = -half_span
    span_hi = half_span
    # Determine leg center offsets (twin legs for <=26w, evenly spaced for wide viaducts)
    if width <= 26:
        leg_centers = [span_lo + 1, span_hi - 1]
    else:
        n_legs = max(3, ((span_hi - span_lo) // 14) + 1)
        leg_centers = []
        for li in range(n_legs):
            lc = span_lo + 1 + int(round(li * (span_hi - span_lo - 2) / max(1, n_legs - 1)))
            leg_centers.append(lc)
    # Top cap beam (3 deep, bevelled ends at a0 in (-1, 1))
    for a0 in (-1, 0, 1):
        d_lo = span_lo + (1 if a0 != 0 else 0)
        d_hi = span_hi - (1 if a0 != 0 else 0)
        for d in range(d_lo, d_hi + 1):
            u, v = x + dx * a0 - dz * d, z + dz * a0 + dx * d
            if top > pier_stop_y(u, v, top):
                put_safe(u, top, v, pier_id, "Bridge/Piers")
    # Cruciform twin/multi legs descending to ground
    for lc in leg_centers:
        for a0, d_off in ((0, -1), (0, 0), (0, 1), (-1, 0), (1, 0)):
            d = lc + d_off
            u, v = x + dx * a0 - dz * d, z + dz * a0 + dx * d
            sy = pier_stop_y(u, v, top)
            vfill(u, sy + 1, top - 1, v, pier_id, "Bridge/Piers", safe=True)
            if a0 == 0 and d_off == 0:
                emit_footing(u, sy, top, v, dx, dz)

def place_y_frame(x, y, z, dx, dz, center_d):
    # Exact collum-Y_01 (18x19x2): 2 thick along bridge, 2-wide shaft, 4-layer flared Y-head
    top = y - 2
    cx, cz = x - dz * center_d, z + dx * center_d
    neg_out = dir_name(dz, -dx)
    pos_out = dir_name(-dz, dx)
    neg_in = pos_out
    pos_in = neg_out
    # 2x2 central shaft descending to ground
    for a0 in (0, 1):
        for sd in (-1, 0):
            u, v = cx + dx * a0 - dz * sd, cz + dz * a0 + dx * sd
            sy = pier_stop_y(u, v, top)
            vfill(u, sy + 1, top - 4, v, pier_id, "Bridge/Piers", safe=True)
            emit_footing(u, sy, top - 4, v, dx, dz)
    # Exact 4 flared layers (offsets relative to sd=0):
    # drop=3: 6w (-3..2), drop=2: 10w (-5..4), drop=1: 14w (-7..6) with 2w slot, drop=0: 18w (-9..8) with 6w slot
    layers = [
        (3, -3, 2, None, None),
        (2, -5, 4, None, None),
        (1, -7, 6, -1, 0),
        (0, -9, 8, -3, 2),
    ]
    for drop, lo, hi, gap_lo, gap_hi in layers:
        ly = top - drop
        for a0 in (0, 1):
            for sd in range(lo, hi + 1):
                if gap_lo is not None and gap_lo <= sd <= gap_hi:
                    continue
                u, v = cx + dx * a0 - dz * sd, cz + dz * a0 + dx * sd
                if ly <= pier_stop_y(u, v, top):
                    continue
                if sd == lo:
                    put_safe(u, ly, v, stair_blk(corbel_id, neg_in, "top"), "Bridge/Piers")
                elif sd == hi:
                    put_safe(u, ly, v, stair_blk(corbel_id, pos_in, "top"), "Bridge/Piers")
                elif gap_lo is not None and sd == gap_lo - 1:
                    put_safe(u, ly, v, stair_blk(corbel_id, neg_out, "bottom"), "Bridge/Piers")
                elif gap_hi is not None and sd == gap_hi + 1:
                    put_safe(u, ly, v, stair_blk(corbel_id, pos_out, "bottom"), "Bridge/Piers")
                else:
                    put_safe(u, ly, v, pier_id, "Bridge/Piers")

def place_large_y(x, y, z, dx, dz, center_d):
    # Exact collum_-Y_large_A (35x36x5): 5 thick along bridge, 3-wide shaft, 6-layer flared cantilever
    top = y - 2
    cx, cz = x - dz * center_d, z + dx * center_d
    neg_out = dir_name(dz, -dx)
    pos_out = dir_name(-dz, dx)
    neg_in = pos_out
    pos_in = neg_out
    # 5x3 shaft descending to ground
    for a0 in range(-2, 3):
        for sd in (-1, 0, 1):
            u, v = cx + dx * a0 - dz * sd, cz + dz * a0 + dx * sd
            sy = pier_stop_y(u, v, top)
            vfill(u, sy + 1, top - 6, v, pier_id, "Bridge/Piers", safe=True)
            if a0 in (-2, 2) or sd in (-1, 1):
                emit_footing(u, sy, top - 6, v, dx, dz)
    layers = [
        (5, -2, 2, None, None),
        (4, -5, 5, None, None),
        (3, -8, 8, None, None),
        (2, -11, 11, 0, 0),
        (1, -14, 14, -3, 3),
        (0, -17, 17, -6, 6),
    ]
    for drop, lo, hi, gap_lo, gap_hi in layers:
        ly = top - drop
        for a0 in range(-2, 3):
            for sd in range(lo, hi + 1):
                if gap_lo is not None and gap_lo <= sd <= gap_hi:
                    continue
                u, v = cx + dx * a0 - dz * sd, cz + dz * a0 + dx * sd
                if ly <= pier_stop_y(u, v, top):
                    continue
                if sd == lo:
                    put_safe(u, ly, v, stair_blk(corbel_id, neg_in, "top"), "Bridge/Piers")
                elif sd == hi:
                    put_safe(u, ly, v, stair_blk(corbel_id, pos_in, "top"), "Bridge/Piers")
                elif gap_lo is not None and sd == gap_lo - 1:
                    put_safe(u, ly, v, stair_blk(corbel_id, neg_out, "bottom"), "Bridge/Piers")
                elif gap_hi is not None and sd == gap_hi + 1:
                    put_safe(u, ly, v, stair_blk(corbel_id, pos_out, "bottom"), "Bridge/Piers")
                else:
                    put_safe(u, ly, v, pier_id, "Bridge/Piers")

def stamp_custom_pier(x, y, z, dx, dz):
    # Stamps Custom_Pier under y-2 and extends its lowest layer columns straight down to pier_stop_y
    top = y - 2
    min_v = min([b[1] for b in custom])
    max_v = max([b[1] for b in custom])
    y_shift = top - max_v
    stamp_rot(custom, x, y_shift, z, dx, dz, "Bridge/Piers", skip_existing=True)
    for u0, v0, w0, blk in custom:
        if v0 != min_v: continue
        wx = x + dx * u0 - dz * w0
        wz = z + dz * u0 + dx * w0
        sy = pier_stop_y(wx, wz, top)
        vfill(wx, sy + 1, y_shift + v0 - 1, wz, blk, "Bridge/Piers", safe=True)
        emit_footing(wx, sy, top, wz, dx, dz)

for idx, rw in enumerate(rows):
    ii, x, y, z, dx, dz, m, half, style, prev_m, nxt_m, px, pz = rw
    if m != "BRIDGE":
        continue
    width = width_for(m)
    left = -(width // 2)
    right = left + width - 1
    bend = (px != dx or pz != dz)
    is_step = incline_posts and ((idx > 0 and rows[idx - 1][2] != y) or (idx + 1 < len(rows) and rows[idx + 1][2] != y))

    # Standalone bridge deck (disabled inside Alignment master since Roadway emits it!)
    if include_deck:
        dashed_on = (ii % 8) < 4
        for d in range(left, right + 1):
            j = d - left
            kind, ssign, _ = classify_column(j, width, m)
            cells = emit_miter_cells(idx, rw, d, prev_info, next_info)
            for u, v, edx, edz, is_piv, turn in cells:
                neg_out = dir_name(edz, -edx)
                pos_out = dir_name(-edz, edx)
                out_dir = neg_out if ssign <= 0 else pos_out
                in_dir = opp_dir(out_dir)
                if kind == "bridge_edge":
                    put_safe(u, y - 1, v, stair_blk(corbel_id, in_dir, "top"), "Bridge/Deck")
                    put_safe(u, y, v, pier_id, "Bridge/Deck")
                elif kind == "curb":
                    put_safe(u, y - 1, v, pier_id, "Bridge/Deck")
                    put_safe(u, y, v, stair_blk(curb_id, out_dir, "bottom"), "Bridge/Deck")
                    put_safe(u, y + 1, v, guard_id, "Bridge/Deck")
                    if is_step:
                        put_safe(u, y + 2, v, guard_id, "Bridge/Deck")
                elif kind == "edge":
                    put_safe(u, y - 1, v, pier_id, "Bridge/Deck")
                    put_safe(u, y, v, mark_id, "Bridge/Deck")
                    if lights == 1 and ii % 4 == 0:
                        put_safe(u, y + 1, v, "minecraft:torch", "Roadway/Lighting")
                elif kind == "dash":
                    put_safe(u, y - 1, v, pier_id, "Bridge/Deck")
                    put_safe(u, y, v, mark_id if dashed_on else pave_id, "Bridge/Deck")
                else:
                    put_safe(u, y - 1, v, pier_id, "Bridge/Deck")
                    put_safe(u, y, v, pave_id, "Bridge/Deck")

    # Corner overhang bracket at 90 deg bends
    if bend:
        for d in (left + 1, right - 1):
            u, v = x - dz * d, z + dx * d
            in_d = opp_dir(dir_name(dz, -dx) if d < 0 else dir_name(-dz, dx))
            put_safe(u, y - 2, v, stair_blk(corbel_id, in_d, "top"), "Bridge/Deck")

    # Place piers at spacing interval, bends, and abutments
    is_abut = (prev_m != "BRIDGE" or nxt_m != "BRIDGE") and FORCE_MODE == "AUTO"
    if (ii % max(1, int(spacing)) != 0) and (not bend) and (not is_abut):
        continue
    if custom:
        stamp_custom_pier(x, y, z, dx, dz)
        continue
    if is_abut and not bend:
        # Clean vertical bridge abutment backing wall flush with deck end
        for d in range(left + 1, right):
            u, v = x - dz * d, z + dx * d
            sy = pier_stop_y(u, v, y - 2)
            vfill(u, sy + 1, y - 2, v, pier_id, "Bridge/Piers", safe=True)
            if emit_protect:
                geo.role_box(u, sy, v, u, sy, v, "PROTECT", "Earthworks/PROTECT")
        continue
    variant = int(style) if style in ("0", "1", "2") else int(pier_style)
    if variant == 0:
        place_h_frame(x, y, z, dx, dz, width)
    elif variant == 1:
        if profile == 2 or (profile == 3 and dual_carriageway and width >= 34):
            # Twin Y-frames centered cleanly under each carriageway
            c_off = max(9, width // 4)
            place_y_frame(x, y, z, dx, dz, -c_off)
            place_y_frame(x, y, z, dx, dz, c_off)
        else:
            place_y_frame(x, y, z, dx, dz, 0)
    else:
        if width >= 44:
            place_large_y(x, y, z, dx, dz, -10)
            place_large_y(x, y, z, dx, dz, 10)
        else:
            place_large_y(x, y, z, dx, dz, 0)
'''

STAGES = {
    "roadway": (ROADWAY, ["Custom_Road_Overlay"], "AUTO", ""),
    "trench":  (TRENCH,  [],                      "TRENCH", "TRENCH"),
    "tunnel":  (TUNNEL,  ["Custom_Portal"],       "LOW_TUNNEL", "LOW_TUNNEL"),
    "bridge":  (BRIDGE,  ["Support_Floor", "Custom_Pier"], "BRIDGE", "BRIDGE"),
}

def emit_input_line(key):
    pt, label, default, lo, hi, folder, unit, tip = CONTROLS[key]
    unit_part = f' paramUi.unit="{unit}"' if unit else ""
    return (f'top_{key} = number_input name="{label}" integer=true value={default} '
            f'paramUi.min={lo} paramUi.max={hi} paramUi.step=1 paramUi.folder="{folder}"{unit_part} paramUi.tooltip="{tip}"')

def emit_block_line(key):
    label, default, folder, tip = BLOCK_CONTROLS[key]
    return f'blk_{key} = block_state_input name="{label}" block={default} paramUi.folder="{folder}" paramUi.tooltip="{tip}"'

def strip_py_comments(text):
    out = []
    for ln in text.splitlines():
        st = ln.lstrip()
        if st.startswith("#"):
            continue
        out.append(ln)
    return "\n".join(out)

def stage_used_keys(body):
    clean = strip_py_comments(COMMON + body)
    num_keys = [k for k in CONTROLS if re.search(r"\b" + re.escape(k) + r"\b", clean)]
    blk_keys = [k for k in BLOCK_CONTROLS if re.search(r"\b" + re.escape(k) + r"\b", clean)]
    return num_keys, blk_keys

def emit_asset(name, stage_names, parallel_merge=False):
    out = [
        f"# Generated by tools-dev/highway_assets.py — Highway {name.title()} HDA",
        'route = curve_input name="Highway_Route" paramUi.folder="Alignment" paramUi.tooltip="Orthogonal highway centerline route (X/Z turns, optional 1:N elevation steps)."',
        'cutaway = number_input name="Cutaway_Mode" integer=true value=2 paramUi.min=0 paramUi.max=3 paramUi.step=1 paramUi.folder="Display" paramUi.tooltip="0=ON, 1=CUTAWAY_ONLY, 2=WIREFRAME, 3=OFF"',
    ]
    used_num = set()
    used_blk = set()
    declared_geo = set()

    # Declare geometry input sockets
    for st in stage_names:
        for slot in STAGES[st][1]:
            if slot not in declared_geo:
                out.append(f'{slot} = geometry_input name="{slot}"')
                declared_geo.add(slot)

    # Declare all needed scalar & block controls cleanly (grouped by folder order)
    all_num = []
    all_blk = []
    for st in stage_names:
        nk, bk = stage_used_keys(STAGES[st][0])
        for k in nk:
            if name == "alignment" and st == "bridge" and k == "include_deck":
                continue
            if k not in used_num:
                used_num.add(k)
                all_num.append(k)
        for k in bk:
            if k not in used_blk:
                used_blk.add(k)
                all_blk.append(k)
    for k in CONTROLS:
        if k in used_num:
            out.append(emit_input_line(k))
    for k in BLOCK_CONTROLS:
        if k in used_blk:
            out.append(emit_block_line(k))

    # Build Python SOP nodes
    for st in stage_names:
        body, slots, standalone_force, _ = STAGES[st]
        force_val = "AUTO" if name == "alignment" else standalone_force
        # In the master alignment, Roadway always builds the bridge deck so Bridge only builds piers/footings/abutments.
        nk, bk = stage_used_keys(body)
        params = []
        links = ["curve1=route"]
        for k in nk:
            _, label, default, lo, hi, _, _, _ = CONTROLS[k]
            params.append(f'# @param {k} int "{label}" {default} {lo} {hi}')
            if name == "alignment" and st == "bridge" and k == "include_deck":
                links.append(f'{k}=zero_deck')
            else:
                links.append(f'{k}=top_{k}')
        for k in bk:
            label, default, _, _ = BLOCK_CONTROLS[k]
            params.append(f'# @param {k} block "{label}" "{default}"')
            links.append(f'{k}=blk_{k}')
        # Wire geometry inputs
        if st == "bridge":
            links.append("geometry=Support_Floor")
            links.append("geometry2=Custom_Pier")
        elif st == "roadway":
            links.append("geometry2=Custom_Road_Overlay")
        elif st == "tunnel":
            links.append("geometry2=Custom_Portal")
        code = f'FORCE_MODE = "{force_val}"\n' + COMMON + body
        if name == "alignment" and st == "bridge":
            out.append('zero_deck = number name="Align_Disable_Dup_Deck" integer=true value=0')
        out.extend([
            f'{st} = python name="{st}"',
            f'code {st} <<<',
            *params,
            code,
            '>>>',
            f'set {st} ' + " ".join(links),
        ])

    if parallel_merge and len(stage_names) == 4:
        # Clean Houdini-style parallel merge: Roadway > Tunnel > Bridge > Trench
        # Keeps Support_Floor -> Bridge and zero cross-stage group clobbering!
        out.append('m_bt = merge name="Merge_Bridge_Trench" upper=bridge lower=trench')
        out.append('m_tu = merge name="Merge_Tunnel_Sub" upper=tunnel lower=m_bt')
        out.append('m_all = merge name="Merge_Highway_All" upper=roadway lower=m_tu')
        out.append('output m_all')
        out.append('display m_all')
    else:
        out.append(f'output {stage_names[-1]}')
        out.append(f'display {stage_names[-1]}')
    out.append('arrange')
    target = ROOT / f"highway_{name}_hda.vgs"
    target.write_text("\n".join(out) + "\n", encoding="utf-8")
    print(f"Wrote {target} ({len(out)} lines)")

for st in STAGES:
    emit_asset(st, [st], parallel_merge=False)
emit_asset("alignment", ["roadway", "trench", "tunnel", "bridge"], parallel_merge=True)
