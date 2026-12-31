# Skyscraper Generator for the Vitruvius Python node
# @param floors int "Floors" 40 5 100
# @param floor_h int "Floor Height" 5 3 8
# @param radius int "Radius" 18 6 40
# @param plan choice "Plan" Round Triangle Square Pentagon Hexagon Octagon default=Square
# @param roundness float "Corner Roundness" 0.35 0.0 1.0
# @param taper float "Taper" 0.55 0.0 0.9
# @param bulge float "Bulge" 0.12 -0.3 0.4
# @param twist float "Twist" 90.0 -360.0 360.0
# @param lattice choice "Lattice" Diagrid "Diagrid + Columns" Fins None
# @param beams int "Beams" 8 2 24
# @param module int "Floors per Diamond" 3 1 8
# @param girder_w float "Girder Width" 1.2 0.6 3.0
# @param windows choice "Window Variation" "Per Window" "Per Floor" Uniform
# @param variety float "Variety" 0.25 0.0 1.0
# @param garden_every int "Sky Garden Every" 9 0 30
# @param mech_every int "Mechanical Floor Every" 15 0 40
# @param lobby bool "Double-Height Lobby" true
# @param girder_out int "Lattice Depth" 1 0 2
# @param frame_out int "Floor Edge Depth" 0 0 2
# @param slab_thick int "Slab Thickness" 2 1 2
# @param light_ring choice "Light Ring" Both Floor Ceiling None
# @param core_mode choice "Core" "Space for Core" "Simple Shaft" None
# @param core_w int "Core Width" 9 3 31
# @param core_d int "Core Depth" 9 3 31
# @param pods int "Workstations per Floor" 4 0 40
# @param pod_style choice "Workstation Style" "Glass Pod" "Base Only" "Block Only"
# @param pod_gap int "Workstation Spacing" 3 1 16
# @param pod_h int "Pod Glass Height" 3 1 6
# @param asset_sink int "Asset Sink Into Floor" 1 0 3
# @param shaft bool "Extra Shaft" false
# @param shaft_w int "Extra Shaft Width" 3 1 15
# @param shaft_d int "Extra Shaft Depth" 3 1 15
# @param shaft_x int "Extra Shaft X" 7 -30 30
# @param shaft_z int "Extra Shaft Z" 0 -30 30
# @param crown_floors int "Open Crown Floors" 2 0 8
# @param spire int "Spire Height" 24 0 80
# @param variant int "Variant" 0 0 999
# @param b_girder block "Girder" "minecraft:gray_concrete"
# @param b_glass block "Glass" "minecraft:white_stained_glass"
# @param b_glass2 block "Glass (Tinted)" "minecraft:light_gray_stained_glass"
# @param b_frame block "Frame / Edge" "minecraft:white_concrete"
# @param b_slab block "Floor Top Block" "minecraft:smooth_stone"
# @param b_ceiling block "Floor Bottom Block" "minecraft:smooth_stone"
# @param b_light block "Light Ring Block" "minecraft:sea_lantern"
# @param b_station block "Workstation (Villager Job Block)" "minecraft:brewing_stand"
# @param b_pod_base block "Pod Base" "minecraft:sea_lantern"
# @param b_pod_glass block "Pod Glass" "minecraft:glass"
# @param b_core block "Core Block" "minecraft:stone"
# @param b_plant block "Sky Garden Plants" "minecraft:azalea_leaves"
#
# Floors: a floor layer on top and, with Slab Thickness 2, a ceiling layer below it
# whose outermost ring (1 block, along the glass) is the light ring. The core area
# (Core Width x Core Depth, centred on 0,0, not twisted) is left empty for your own
# core, or gets a plain shaft. Extra Shaft (off by default) keeps a second opening
# free on every floor, e.g. for a lift. Light Ring puts sea lanterns along the glass
# in the floor, the ceiling or both.
# Workstations: up to "Workstations per Floor" on the largest floor, fewer on smaller
# floors (a floor with 60 % of the area gets 60 %). Each sits in the floor: a 3x3 Pod
# Base set into the floor's top layer, the Workstation block on its middle and a ring
# of Pod Glass around it. Plug a workstation asset into input 2 to use it instead: its
# lowest layer(s) (Asset Sink Into Floor) go into the floor, centred on each point.
# Groups for downstream nodes: shell, girder, glass, frame, slab, ceiling,
# floor_light, roof, core, plants, spire, pod, workstation, floor_<n> (everything of floor n).
# Every window is a cell between the lattice members; its pattern comes from hash(cell, floor), so each floor and
# each window can differ. Change any block above without touching the code.
import math

TAU = 2 * math.pi
SIDES = [0, 3, 4, 5, 6, 8][int(plan)]
LAT = int(lattice)      # 0 diagrid, 1 diagrid + columns, 2 fins, 3 none
WIN = int(windows)      # 0 per window, 1 per floor, 2 uniform
R0 = float(radius)
FH = int(floor_h)
SEED = int(variant) * 7919 + int(seed)

# ---- floors: base height of every floor -------------------------------------
bases = []
y = 0
for f in range(int(floors)):
    bases.append(y)
    y += FH * 2 if (f == 0 and lobby) else FH
H = y                                   # top of the shell
crown_from = max(1, int(floors) - int(crown_floors))
roof_y = bases[crown_from] if crown_from < int(floors) else H
floor_of = []
for f in range(int(floors)):
    top = bases[f + 1] if f + 1 < int(floors) else H
    for yy in range(bases[f], top):
        floor_of.append(f)

# ---- plan and profile ---------------------------------------------------------
if SIDES:
    SEG = TAU / SIDES
    POLY_MIN = math.cos(SEG / 2)
else:
    SEG = 0
    POLY_MIN = 1.0
SHAPE_MIN = roundness + (1 - roundness) * POLY_MIN

def profile(t):
    return R0 * (1 - taper * t * t) * (1 + bulge * math.sin(t * math.pi))

def plan_r(local):                      # 0..1 factor of the radius at a local angle
    if not SIDES:
        return 1.0
    m = local % SEG - SEG / 2
    return roundness + (1 - roundness) * (POLY_MIN / math.cos(m))

def cell_hash(i, j, k, salt):
    return hash(i, j, k, SEED + salt)

# ---- window patterns ----------------------------------------------------------
# 0 clear  1 mullions  2 transom  3 spandrel  4 tinted  5 grid  6 louvers  7 checker
# Weighted so the facade stays mostly glass; louvers are kept for mechanical floors.
PICK = [0, 0, 0, 0, 1, 1, 1, 2, 2, 2, 3, 4, 4, 5, 7]
BASE = [0, 1, 2]
base_pat = BASE[int(hash(1, 2, 3, SEED) * len(BASE))]

def pattern_for(i, j, f):
    p = base_pat
    if WIN <= 1 and cell_hash(f, 0, 0, 11) < variety:
        p = BASE[int(cell_hash(f, 0, 0, 12) * len(BASE))]
    if WIN == 0 and cell_hash(i, j, f, 13) < variety:
        p = PICK[int(cell_hash(i, j, f, 14) * len(PICK))]
    return p

def window_block(p, i, j, f, a_blk, yy, fh):
    h = cell_hash(i, j, f, 21)
    if p == 0:
        return b_glass, "glass"
    if p == 1:
        return (b_frame, "frame") if a_blk % (2 + int(h * 3)) == 0 else (b_glass, "glass")
    if p == 2:
        return (b_frame, "frame") if yy == 1 + int(h * (fh - 2)) else (b_glass, "glass")
    if p == 3:
        return (b_frame, "frame") if yy <= max(1, int(h * (fh - 1))) else (b_glass, "glass")
    if p == 4:
        return b_glass2, "glass"
    if p == 5:
        if a_blk % 3 == 0 or yy == fh // 2:
            return b_frame, "frame"
        return b_glass, "glass"
    if p == 6:
        return (b_frame, "frame") if yy % 2 == 1 else (b_glass2, "glass")
    return (b_glass2, "glass") if (a_blk + yy) % 2 == 0 else (b_glass, "glass")

def put(x, y, z, block, tag, tag2=None):
    geo.set(x, y, z, block)
    geo.add_to_group(tag, x, y, z)
    if tag2:
        geo.add_to_group(tag2, x, y, z)

# ---- core space and floor construction -----------------------------------------
CORE = int(core_mode)       # 0 space for your core, 1 simple shaft, 2 none
CX0 = -(int(core_w) // 2)
CX1 = CX0 + int(core_w) - 1
CZ0 = -(int(core_d) // 2)
CZ1 = CZ0 + int(core_d) - 1
BIG = 1 << 20
starts = {}
for f in range(int(floors)):
    starts[bases[f]] = f

SX0 = int(shaft_x) - int(shaft_w) // 2
SX1 = SX0 + int(shaft_w) - 1
SZ0 = int(shaft_z) - int(shaft_d) // 2
SZ1 = SZ0 + int(shaft_d) - 1

def in_core(x, z):
    if shaft and SX0 <= x <= SX1 and SZ0 <= z <= SZ1:
        return True              # extra shaft: always left open
    return CORE < 2 and CX0 <= x <= CX1 and CZ0 <= z <= CZ1

LR = int(light_ring)          # 0 both, 1 floor, 2 ceiling, 3 none
FLOOR_CELLS = {}
NFLOORS = int(floors)

def inside_at(x, z, lo_z, hi_z):
    return x in hi_z and lo_z[x] <= z <= hi_z[x]

def extrude(x, y, z, k, block, tag, tag2, lo_z, hi_z):
    # thickens a facade block outwards: k more blocks along every side that faces out
    if k <= 0:
        return
    for dx, dz in ((1, 0), (-1, 0), (0, 1), (0, -1)):
        if inside_at(x + dx, z + dz, lo_z, hi_z):
            continue
        for i in range(1, k + 1):
            nx = x + dx * i
            nz = z + dz * i
            if not geo.has(nx, y, nz):
                put(nx, y, nz, block, tag, tag2)

def fill_slab(y, lo_z, hi_z, a_ends, b_starts, block, tag, level, ring, full):
    # inside the facade; ring: the cells touching the facade become the light ring
    n = 0
    for x in hi_z:
        r_lo = max([a_ends.get(x + k, -BIG) for k in (-1, 0, 1)])
        r_hi = min([b_starts.get(x + k, BIG) for k in (-1, 0, 1)]) - 1
        z0 = lo_z[x] if full else a_ends[x]
        z1 = hi_z[x] + 1 if full else b_starts[x]
        for z in range(z0, z1):
            if in_core(x, z) or geo.has(x, y, z):
                continue
            if ring and (z <= r_lo or z >= r_hi):
                put(x, y, z, b_light, "floor_light", level)
            else:
                put(x, y, z, block, tag, level)
                if tag == "slab":
                    if level not in FLOOR_CELLS:
                        FLOOR_CELLS[level] = []
                    FLOOR_CELLS[level].append((x, z))
            n += 1
    return n

# ---- the tower, layer by layer ------------------------------------------------
counts = {"girder": 0, "glass": 0, "frame": 0, "slab": 0}
core_warned = False
for y in range(H):
    t = y / H
    tw = math.radians(twist * t)
    rp = profile(t)
    r_in = rp * SHAPE_MIN               # nothing is outside this
    r_out = rp                          # nothing is inside beyond this
    f = floor_of[y]
    yy = y - bases[f]
    fh = (bases[f + 1] if f + 1 < int(floors) else H) - bases[f]
    is_slab = yy == 0
    crown = f >= crown_from
    garden = garden_every > 0 and f > 0 and f % garden_every == 0 and not crown
    mech = mech_every > 0 and f > 0 and f % mech_every == 0 and not crown and not garden
    slab_here = is_slab and (not crown or y == roof_y)
    up = y + 1
    ceiling_here = slab_thick >= 2 and y > 0 and up in starts and (starts[up] < crown_from or up == roof_y)
    if roof_y >= H and up == H:
        ceiling_here = slab_thick >= 2          # under the flat roof

    # the outline: for each x column, the z interval inside the plan (the plan is convex)
    S = int(r_out) + 1
    lo_z = {}
    hi_z = {}
    for x in range(-S, S + 1):
        if x * x > r_out * r_out:
            continue
        top = int(math.sqrt(r_out * r_out - x * x))
        z = top
        while z >= -top and math.sqrt(x * x + z * z) > rp * plan_r(math.atan2(z, x) - tw):
            z -= 1
        if z < -top:
            continue
        hi_z[x] = z
        z = -top
        while math.sqrt(x * x + z * z) > rp * plan_r(math.atan2(z, x) - tw):
            z += 1
        lo_z[x] = z

    a_ends = {}
    b_starts = {}
    for x in hi_z:
        lo, hi = lo_z[x], hi_z[x]
        # a block is on the facade when a side neighbour is outside
        in_lo = max(lo_z.get(x - 1, BIG), lo_z.get(x + 1, BIG))
        in_hi = min(hi_z.get(x - 1, -BIG), hi_z.get(x + 1, -BIG))
        a_end = min(max(lo + 1, in_lo), hi + 1)
        b_start = max(min(hi - 1, in_hi) + 1, a_end)
        a_ends[x] = a_end
        b_starts[x] = b_start
        edge_zs = list(range(lo, a_end)) + list(range(b_start, hi + 1))

        if garden and yy == 1:
            g_lo = max([lo_z.get(x + k, BIG) for k in range(-2, 3)]) + 2
            g_hi = min([hi_z.get(x + k, -BIG) for k in range(-2, 3)]) - 2
            for z in range(a_end, b_start):
                if z <= g_lo or z >= g_hi:
                    put(x, y, z, b_plant, "plants")

        for z in edge_zs:
            d = math.sqrt(x * x + z * z)
            local = math.atan2(z, x) - tw
            # lattice coordinates on the facade
            u = (local / TAU) % 1.0
            s = u * beams
            arc = TAU * d / beams                       # blocks between two beams
            span = module * FH
            v = y / span
            k = arc / span                              # horizontal shift per layer
            half = max(girder_w / 2 * math.sqrt(1 + k * k), (k + 1) / 2)
            col_half = max(girder_w / 2, 0.5)
            girder = False
            if LAT <= 1:
                dp = abs((s + v) - math.floor(s + v + 0.5)) * arc
                dm = abs((s - v) - math.floor(s - v + 0.5)) * arc
                girder = dp < half or dm < half
            if LAT == 1 or LAT == 2:
                dc = abs(s - math.floor(s + 0.5)) * arc
                girder = girder or dc < col_half
            if girder:
                put(x, y, z, b_girder, "shell", "girder")
                extrude(x, y, z, girder_out, b_girder, "shell", "girder", lo_z, hi_z)
                counts["girder"] += 1
                continue
            if crown and not slab_here:
                continue                                 # open crown: lattice only
            if is_slab:
                put(x, y, z, b_frame, "shell", "frame")
                extrude(x, y, z, frame_out, b_frame, "shell", "frame", lo_z, hi_z)
                counts["frame"] += 1
                continue

            # window cell between the lattice members
            if LAT <= 1:
                ci, cj = math.floor(s + v), math.floor(s - v)
            else:
                ci, cj = math.floor(s), 0
            a_blk = math.floor(u * TAU * d)
            if mech:
                p = 6
            elif garden or (f == 0 and lobby):
                p = 0 if yy < fh - 1 else 2
            else:
                p = pattern_for(ci, cj, f)
            block, tag = window_block(p, ci, cj, f, a_blk, yy, fh)
            put(x, y, z, block, "shell", tag)
            counts[tag] += 1

    # floor, ceiling (with the light ring) and roof inside the outline
    if slab_here:
        is_roof = y == roof_y and roof_y > 0
        level = "roof" if is_roof else "floor_" + str(f)
        ring = not is_roof and (LR <= 1 or (LR == 2 and slab_thick < 2))
        counts["slab"] += fill_slab(y, lo_z, hi_z, a_ends, b_starts, b_slab,
                                    "roof" if is_roof else "slab", level, ring, is_roof)
    if ceiling_here:
        level = "floor_" + str(starts[up]) if up in starts else "roof"
        counts["slab"] += fill_slab(y, lo_z, hi_z, a_ends, b_starts, b_ceiling, "ceiling", level, LR == 0 or LR == 2, False)

    # core: the space stays empty; a simple shaft gets walls up to the roof
    if CORE < 2 and y < roof_y:
        if not core_warned and max(-CX0, CX1 + 1, -CZ0, CZ1 + 1) * 1.42 > r_in:
            print("note: the core is wider than the floors from y =", y)
            core_warned = True
        if CORE == 1:
            for x in range(CX0, CX1 + 1):
                for z in range(CZ0, CZ1 + 1):
                    if x == CX0 or x == CX1 or z == CZ0 or z == CZ1:
                        put(x, y, z, b_core, "core")

# ---- flat roof when there is no open crown ----------------------------------
if roof_y >= H:
    rp = profile(1.0)
    tw = math.radians(twist)
    S = int(rp) + 1
    for x in range(-S, S + 1):
        for z in range(-S, S + 1):
            if math.hypot(x, z) <= rp * plan_r(math.atan2(z, x) - tw):
                put(x, H, z, b_slab, "roof")
    H += 1

# ---- spire ---------------------------------------------------------------------
for i in range(int(spire)):
    y = H + i
    w = 1 if i > spire * 0.4 else 2
    if i > spire * 0.8:
        w = 0
    for x in range(-w, w + 1):
        for z in range(-w, w + 1):
            if abs(x) + abs(z) <= w:
                put(x, y, z, b_girder, "spire")


# ---- workstations: scattered on every floor, fewer on smaller floors -------------
POD = int(pod_style)             # 0 glass pod, 1 base only, 2 block only
ASSET = geo2.bounds()            # a workstation asset plugged into input 2 replaces the built-in pod
if ASSET is not None:
    AX0, AY0, AZ0, AX1, AY1, AZ1 = ASSET
    ACX = AX0 + (AX1 - AX0 + 1) // 2
    ACZ = AZ0 + (AZ1 - AZ0 + 1) // 2
    FX0, FX1, FZ0, FZ1 = AX0 - ACX, AX1 - ACX, AZ0 - ACZ, AZ1 - ACZ
    ASSET_BLOCKS = geo2.blocks()
    ASSET_H = AY1 - AY0 + 1 - int(asset_sink)
else:
    PR = 0 if POD == 2 else 1    # half-size of a pod's footprint
    FX0, FX1, FZ0, FZ1 = -PR, PR, -PR, PR
pods_placed = 0
too_tall = 0
if pods > 0 and len(FLOOR_CELLS) > 0:
    biggest = max([len(c) for c in FLOOR_CELLS.values()])
    for f in range(NFLOORS):
        level = "floor_" + str(f)
        cells = FLOOR_CELLS.get(level)
        if cells is None:
            continue
        nxt = bases[f + 1] if f + 1 < NFLOORS else H
        free = nxt - bases[f] - 1 - (1 if slab_thick >= 2 else 0)
        if ASSET is not None and ASSET_H > free:
            too_tall += 1
            continue
        if free < 1:
            continue
        hp = max(0, min(int(pod_h), free))
        want = int(round(pods * len(cells) / biggest))
        if want <= 0:
            continue
        keys = {}
        for x, z in cells:
            keys[(x + 2048) * 4096 + z + 2048] = 1
        cands = [[hash(x, f, z, SEED + 17), x, z] for x, z in cells]
        cands.sort()
        gap = max(FX1 - FX0, FZ1 - FZ0) + 1 + int(pod_gap)
        chosen = []
        for c in cands:
            if len(chosen) >= want:
                break
            x, z = c[1], c[2]
            near = False
            for p in chosen:
                if abs(p[0] - x) < gap and abs(p[1] - z) < gap:
                    near = True
                    break
            if near:
                continue
            # the footprint and one cell around it must be floor (not glass, core or shaft)
            ok = True
            for dx in range(FX0 - 1, FX1 + 2):
                for dz in range(FZ0 - 1, FZ1 + 2):
                    if (x + dx + 2048) * 4096 + z + dz + 2048 not in keys:
                        ok = False
                        break
                if not ok:
                    break
            if not ok:
                continue
            chosen.append([x, z])
            y0 = bases[f]                # the floor's top layer: pods sit in the floor
            if ASSET is not None:
                for ax, ay, az, ab in ASSET_BLOCKS:
                    px, py, pz = x + ax - ACX, y0 + 1 + ay - AY0 - int(asset_sink), z + az - ACZ
                    if geo.has(px, py, pz):
                        geo.remove(px, py, pz)
                    put(px, py, pz, ab, "pod", level)
            elif POD == 2:
                put(x, y0 + 1, z, b_station, "workstation", level)
            else:
                for dx in (-1, 0, 1):
                    for dz in (-1, 0, 1):
                        geo.remove(x + dx, y0, z + dz)
                        put(x + dx, y0, z + dz, b_pod_base, "pod", level)
                        for k in range(hp if POD == 0 else 0):
                            if dx != 0 or dz != 0:
                                put(x + dx, y0 + 1 + k, z + dz, b_pod_glass, "pod", level)
                put(x, y0 + 1, z, b_station, "workstation", level)
            pods_placed += 1
print("workstations", pods_placed)
if too_tall > 0:
    print("note: the workstation asset is too tall for", too_tall, "floors (raise Floor Height)")

print("height", H + int(spire), "| floors", int(floors), "| blocks", geo.count())
print("girder", counts["girder"], "glass", counts["glass"], "frame", counts["frame"], "slab", counts["slab"])
