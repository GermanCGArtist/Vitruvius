# Twisted Ribbon Tower Generator for the Vitruvius Python node
# A rounded-square tower whose floors turn a little each level. Two opposite sides
# are smooth glass; the other two are "ribbons" with white floor stripes and a white
# border that spirals up the corners and closes in an open arched crown.
# @param floors int "Floors" 45 8 100
# @param floor_h int "Floor Height" 5 3 8
# @param width int "Width" 32 8 64
# @param depth int "Depth" 26 8 64
# @param sharpness float "Corner Sharpness" 3.5 2.0 8.0
# @param twist float "Twist" 150.0 -360.0 360.0
# @param taper float "Taper" 0.08 0.0 0.5
# @param ribbons choice "Ribbon Sides" "Short Sides" "Long Sides" "All Four" None
# @param border_w float "Ribbon Border" 2.0 0.0 5.0
# @param stripe_every int "Stripe Every N Floors" 1 1 4
# @param stripe_h int "Stripe Thickness" 2 1 3
# @param glass_pattern choice "Glass Pattern" Plain Diagrid
# @param d_beams int "Diagrid Beams" 8 2 24
# @param d_module int "Floors per Diamond" 3 1 8
# @param d_width float "Diagrid Width" 1.2 0.6 3.0
# @param glass_lines bool "Floor Lines on Glass" false
# @param stripe_out int "Stripe Depth" 1 0 2
# @param border_out int "Ribbon Border Depth" 1 0 2
# @param diag_out int "Diagrid Depth" 1 0 2
# @param variety float "Glass Variety" 0.08 0.0 1.0
# @param lobby bool "Double-Height Lobby" true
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
# @param crown_h int "Crown Height" 14 0 40
# @param variant int "Variant" 0 0 999
# @param b_glass block "Glass" "minecraft:gray_stained_glass"
# @param b_glass2 block "Glass (Variation)" "minecraft:light_gray_stained_glass"
# @param b_ribbon_glass block "Ribbon Glass" "minecraft:gray_stained_glass"
# @param b_band block "Ribbon Border" "minecraft:white_concrete"
# @param b_stripe block "Stripes" "minecraft:white_concrete"
# @param b_girder block "Diagrid" "minecraft:white_concrete"
# @param b_slab block "Floor Top Block" "minecraft:smooth_stone"
# @param b_ceiling block "Floor Bottom Block" "minecraft:smooth_stone"
# @param b_light block "Light Ring Block" "minecraft:sea_lantern"
# @param b_station block "Workstation (Villager Job Block)" "minecraft:brewing_stand"
# @param b_pod_base block "Pod Base" "minecraft:sea_lantern"
# @param b_pod_glass block "Pod Glass" "minecraft:glass"
# @param b_core block "Core Block" "minecraft:gray_concrete"
#
# Floors: a floor layer on top and, with Slab Thickness 2, a ceiling layer below it
# whose outermost ring (1 block, along the glass) is the light ring. The core area
# (Core Width x Core Depth, centred on 0,0, not twisted) is left empty for your own
# core, or gets a plain shaft. Extra Shaft (off by default) keeps a second opening
# free on every floor, e.g. for a lift. Light Ring puts sea lanterns along the glass
# in the floor, the ceiling or both. Glass Pattern Diagrid puts a lattice on all glass (ribbon glass too).
# Workstations: up to "Workstations per Floor" on the largest floor, fewer on smaller
# floors (a floor with 60 % of the area gets 60 %). Each sits in the floor: a 3x3 Pod
# Base set into the floor's top layer, the Workstation block on its middle and a ring
# of Pod Glass around it. Plug a workstation asset into input 2 to use it instead: its
# lowest layer(s) (Asset Sink Into Floor) go into the floor, centred on each point.
# Groups for downstream nodes: shell, glass, band, stripe, girder, slab, ceiling, floor_light,
# roof, core, crown, pod, workstation, floor_<n> (everything of floor n).
import math

FH = int(floor_h)
NF = int(floors)
A0 = width / 2.0
B0 = depth / 2.0
N = float(sharpness)
SEED = int(variant) * 7919 + int(seed)
RIB = int(ribbons)          # 0 short sides, 1 long sides, 2 all four, 3 none
CORNER = 2 ** (-1.0 / N)    # where a side meets the rounded corner: |x/a| = |z/b| = CORNER

# ---- floors ----------------------------------------------------------------------
bases = []
y = 0
for f in range(NF):
    bases.append(y)
    y += FH * 2 if (f == 0 and lobby) else FH
H = y                        # roof level
TOP = H + int(crown_h)       # the crown frame rises above the roof
floor_of = []
for f in range(NF):
    nxt = bases[f + 1] if f + 1 < NF else H
    for yy in range(bases[f], nxt):
        floor_of.append(f)

def scale_at(t):
    return 1 - taper * t

def r_at(local, a, b):
    # polar radius of the superellipse |x/a|^N + |z/b|^N = 1
    c = abs(math.cos(local)) / a
    s = abs(math.sin(local)) / b
    return (c ** N + s ** N) ** (-1.0 / N)

def put(x, y, z, block, tag, tag2=None):
    geo.set(x, y, z, block)
    geo.add_to_group(tag, x, y, z)
    if tag2:
        geo.add_to_group(tag2, x, y, z)

# ---- core space and floor construction -----------------------------------------
TAU = 2 * math.pi
CORE = int(core_mode)       # 0 space for your core, 1 simple shaft, 2 none
CX0 = -(int(core_w) // 2)
CX1 = CX0 + int(core_w) - 1
CZ0 = -(int(core_d) // 2)
CZ1 = CZ0 + int(core_d) - 1
BIG = 1 << 20
starts = {}
for f in range(NF):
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
NFLOORS = NF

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

def on_diagrid(x, y, z, lx, lz):
    # a lattice that turns with the tower: beams spiral both ways round the plan
    d = math.sqrt(x * x + z * z)
    su = ((math.atan2(lz, lx) / TAU) % 1.0) * d_beams
    arc = TAU * d / d_beams                 # blocks between two beams
    span = d_module * FH
    v = y / span
    kk = arc / span
    half = max(d_width / 2 * math.sqrt(1 + kk * kk), (kk + 1) / 2)
    dp = abs((su + v) - math.floor(su + v + 0.5)) * arc
    dm = abs((su - v) - math.floor(su - v + 0.5)) * arc
    return dp < half or dm < half

counts = {"glass": 0, "band": 0, "girder": 0, "slab": 0}
core_warned = False

for y in range(TOP):
    t = min(y / H, 1.0)
    tw = math.radians(twist * y / H)           # the twist keeps turning through the crown
    k = scale_at(t)
    a = A0 * k
    b = B0 * k
    ct = math.cos(tw)
    st = math.sin(tw)
    crown = y >= H
    if crown:
        f = NF
        yy = 0
    else:
        f = floor_of[y]
        yy = y - bases[f]
    is_slab = (not crown) and yy == 0
    roof = y == H
    ceiling_here = slab_thick >= 2 and y > 0 and (y + 1 in starts or y + 1 == H)
    # the stripes cover the floor construction: ceiling layer below, then the floor
    ys = y + (1 if slab_thick >= 2 else 0)
    stripe_row = False
    if ys < H:
        g = floor_of[ys]
        stripe_row = g % stripe_every == 0 and ys - bases[g] < stripe_h

    # outline: for each x column, the z interval inside the turned superellipse
    R = max(a, b)
    S = int(R) + 1
    lo_z = {}
    hi_z = {}
    for x in range(-S, S + 1):
        if x * x > R * R:
            continue
        top = int(math.sqrt(R * R - x * x))
        z = top
        while z >= -top and math.sqrt(x * x + z * z) > r_at(math.atan2(z, x) - tw, a, b):
            z -= 1
        if z < -top:
            continue
        hi_z[x] = z
        z = -top
        while math.sqrt(x * x + z * z) > r_at(math.atan2(z, x) - tw, a, b):
            z += 1
        lo_z[x] = z

    a_ends = {}
    b_starts = {}
    for x in hi_z:
        lo, hi = lo_z[x], hi_z[x]
        in_lo = max(lo_z.get(x - 1, BIG), lo_z.get(x + 1, BIG))
        in_hi = min(hi_z.get(x - 1, -BIG), hi_z.get(x + 1, -BIG))
        a_end = min(max(lo + 1, in_lo), hi + 1)
        b_start = max(min(hi - 1, in_hi) + 1, a_end)
        a_ends[x] = a_end
        b_starts[x] = b_start
        for z in list(range(lo, a_end)) + list(range(b_start, hi + 1)):
            # local coordinates, untwisted: which side of the plan is this, and where along it
            lx = x * ct + z * st
            lz = -x * st + z * ct
            x_side = abs(lx) / a >= abs(lz) / b
            # 0 in the middle of the side .. 1 where the side turns into the corner
            if x_side:
                along = min(1.0, abs(lz) / b / CORNER)
                half_len = b * CORNER
            else:
                along = min(1.0, abs(lx) / a / CORNER)
                half_len = a * CORNER
            short = (a <= b) == x_side             # the x sides are the short ones when a <= b
            if RIB == 0:
                ribbon = short
            elif RIB == 1:
                ribbon = not short
            else:
                ribbon = RIB == 2
            border = ribbon and (1 - along) * half_len < border_w

            if crown:
                if not ribbon:
                    continue
                # open crown: the ribbon borders rise and meet in an arch over the side
                arch_y = H + crown_h * (0.55 + 0.45 * (1 - along * along))
                if border and y <= arch_y or abs(y - arch_y) < 1.5:
                    put(x, y, z, b_band, "shell", "crown")
                    extrude(x, y, z, border_out, b_band, "shell", "crown", lo_z, hi_z)
                    counts["band"] += 1
                continue

            if ribbon:
                if border:
                    put(x, y, z, b_band, "shell", "band")
                    extrude(x, y, z, border_out, b_band, "shell", "band", lo_z, hi_z)
                    counts["band"] += 1
                elif stripe_row:
                    put(x, y, z, b_stripe, "shell", "stripe")
                    extrude(x, y, z, stripe_out, b_stripe, "shell", "stripe", lo_z, hi_z)
                    counts["band"] += 1
                elif glass_pattern == 1 and on_diagrid(x, y, z, lx, lz):
                    put(x, y, z, b_girder, "shell", "girder")
                    extrude(x, y, z, diag_out, b_girder, "shell", "girder", lo_z, hi_z)
                    counts["girder"] += 1
                else:
                    put(x, y, z, b_ribbon_glass, "shell", "glass")
                    counts["glass"] += 1
                continue

            # glass side, optionally with a diagrid that turns with the tower
            if glass_pattern == 1 and on_diagrid(x, y, z, lx, lz):
                put(x, y, z, b_girder, "shell", "girder")
                extrude(x, y, z, diag_out, b_girder, "shell", "girder", lo_z, hi_z)
                counts["girder"] += 1
                continue
            # one panel per floor and column strip, a few in the other glass
            panel = math.floor((along * half_len + 0.5) / 3)
            block = b_glass
            if hash(panel, f, 1 if lx + lz > 0 else 0, SEED) < variety:
                block = b_glass2
            if glass_lines and is_slab:
                block = b_glass2
            put(x, y, z, block, "shell", "glass")
            counts["glass"] += 1

    # floor, ceiling (with the light ring) and roof inside the outline
    if is_slab or roof:
        level = "roof" if roof else "floor_" + str(f)
        ring = not roof and (LR <= 1 or (LR == 2 and slab_thick < 2))
        counts["slab"] += fill_slab(y, lo_z, hi_z, a_ends, b_starts, b_slab,
                                    "roof" if roof else "slab", level, ring, roof)
    if ceiling_here:
        level = "floor_" + str(starts[y + 1]) if y + 1 in starts else "roof"
        counts["slab"] += fill_slab(y, lo_z, hi_z, a_ends, b_starts, b_ceiling, "ceiling", level, LR == 0 or LR == 2, False)

    # core: the space stays empty; a simple shaft gets walls up to the roof
    if CORE < 2 and y < H:
        if not core_warned and max(-CX0, CX1 + 1, -CZ0, CZ1 + 1) * 1.42 > min(a, b) * CORNER * 1.41:
            print("note: the core is wider than the floors from y =", y)
            core_warned = True
        if CORE == 1:
            for x in range(CX0, CX1 + 1):
                for z in range(CZ0, CZ1 + 1):
                    if x == CX0 or x == CX1 or z == CZ0 or z == CZ1:
                        put(x, y, z, b_core, "core")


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

print("height", TOP, "| floors", NF, "| blocks", geo.count())
print("glass", counts["glass"], "band", counts["band"], "girder", counts["girder"], "slab", counts["slab"])
