# Twisted Ribbon Tower Generator for the Vitruvius Python node
# A rounded-square tower whose floors turn a little each level. Two opposite sides
# are smooth glass; the other two are "ribbons" with white floor stripes and a white
# border that spirals up the corners and closes in an open arched crown.
# @param floors int "Floors" 45 8 120
# @param floor_h int "Floor Height" 4 3 8
# @param width int "Width" 32 8 64
# @param depth int "Depth" 26 8 64
# @param sharpness float "Corner Sharpness" 3.5 2.0 8.0
# @param twist float "Twist" 150.0 -360.0 360.0
# @param taper float "Taper" 0.08 0.0 0.5
# @param ribbons choice "Ribbon Sides" "Short Sides" "Long Sides" "All Four" None
# @param border_w float "Ribbon Border" 2.0 0.0 5.0
# @param stripe_every int "Stripe Every N Floors" 1 1 4
# @param stripe_h int "Stripe Thickness" 1 1 3
# @param glass_lines bool "Floor Lines on Glass" false
# @param variety float "Glass Variety" 0.08 0.0 1.0
# @param lobby bool "Double-Height Lobby" true
# @param core bool "Core" true
# @param crown_h int "Crown Height" 14 0 40
# @param variant int "Variant" 0 0 999
# @param b_glass block "Glass" "minecraft:gray_stained_glass"
# @param b_glass2 block "Glass (Variation)" "minecraft:light_gray_stained_glass"
# @param b_ribbon_glass block "Ribbon Glass" "minecraft:gray_stained_glass"
# @param b_band block "Ribbon / Stripes" "minecraft:white_concrete"
# @param b_slab block "Floor Slab" "minecraft:smooth_stone"
# @param b_core block "Core Block" "minecraft:gray_concrete"
#
# Groups for downstream nodes: shell, glass, band, slab, roof, core, crown,
# floor_<n> (slab of floor n).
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

counts = {"glass": 0, "band": 0, "slab": 0}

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

    BIG = 1 << 20
    for x in hi_z:
        lo, hi = lo_z[x], hi_z[x]
        in_lo = max(lo_z.get(x - 1, BIG), lo_z.get(x + 1, BIG))
        in_hi = min(hi_z.get(x - 1, -BIG), hi_z.get(x + 1, -BIG))
        a_end = min(max(lo + 1, in_lo), hi + 1)
        b_start = max(min(hi - 1, in_hi) + 1, a_end)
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
                    counts["band"] += 1
                continue

            if ribbon:
                stripe = f % stripe_every == 0 and yy < stripe_h
                if border or stripe:
                    put(x, y, z, b_band, "shell", "band")
                    counts["band"] += 1
                else:
                    put(x, y, z, b_ribbon_glass, "shell", "glass")
                    counts["glass"] += 1
                continue

            # smooth glass side: one panel per floor and column strip, a few in the other glass
            panel = math.floor((along * half_len + 0.5) / 3)
            block = b_glass
            if hash(panel, f, 1 if lx + lz > 0 else 0, SEED) < variety:
                block = b_glass2
            if glass_lines and is_slab:
                block = b_glass2
            put(x, y, z, block, "shell", "glass")
            counts["glass"] += 1

    # floor slabs and the roof
    if is_slab or roof:
        tag = "roof" if roof else "slab"
        level = "roof" if roof else "floor_" + str(f)
        for x in hi_z:
            for z in range(lo_z[x], hi_z[x] + 1):
                if roof or not geo.has(x, y, z):
                    if roof and geo.has(x, y, z) and geo.get(x, y, z) == b_band:
                        continue
                    put(x, y, z, b_slab, tag, level)
                    counts["slab"] += 1

    # core: a hollow square shaft up to the roof
    if core and y < H:
        c = int(max(2, min(a, b) * 0.3))
        for i in range(-c, c + 1):
            for x, z in ((i, -c), (i, c), (-c, i), (c, i)):
                put(x, y, z, b_core, "core")
        if is_slab:
            for x in range(-c + 1, c):
                for z in range(-c + 1, c):
                    geo.remove(x, y, z)

print("height", TOP, "| floors", NF, "| blocks", geo.count())
print("glass", counts["glass"], "band", counts["band"], "slab", counts["slab"])
