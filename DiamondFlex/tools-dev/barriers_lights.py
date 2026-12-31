# Connected stone_brick_wall guardrails, highway-only perimeter iron_bars acoustic fence
# (no fencing on Bundesstrasse crossroad approaches!), and complete off-railing lighting.
r_out_stripe, r_hwy_curb, r_hwy_verge = hwy_metrics(hwy_lanes)
r_cross_stripe, r_cross_curb = cross_metrics(cross_lanes)
w_ramp, ramp_gap, z_ramp, z_bridge, z_merge, shift_len = ramp_metrics(hwy_lanes, ramp_lanes, ramp_style)
deck_h = clearance + 3
hwy_half = hwy_half_len(hwy_lanes, cross_lanes, ramp_lanes, ramp_style, ramp_grade, taper_len, hwy_stub, clearance, sw_off, se_on, ne_off, nw_on)
cross_half = cross_half_len(hwy_lanes, ramp_lanes, ramp_style, cross_approach, clearance, cross_north_y, cross_south_y)

blocks_map = {}
for x, y, z, m in geo1.blocks():
    geo.set(x, y, z, m)
    blocks_map[(x, y, z)] = m

torch_block = "minecraft:torch"

def set_b(x, y, z, m):
    geo.set(x, y, z, m)
    blocks_map[(x, y, z)] = m

walls = {}
fences = {}   # (x, y_sill, z) -> is_forced_post (0 or 1)
berm_torches = {}

quads = [
    (-1, 1, sw_off),
    (1, 1, se_on),
    (1, -1, ne_off),
    (-1, -1, nw_on),
]
q_st = {}
for sx, sz, off in quads:
    q_st[(sx, sz)] = (off,) + quad_stations(
        hwy_lanes, cross_lanes, ramp_lanes, ramp_style, ramp_grade, taper_len, clearance, off
    )

r_aux_curb = z_merge + w_ramp

# 1. Highway median & outer guardrails + highway perimeter acoustic fence
for x in range(-hwy_half, hwy_half + 1):
    a = abs(x)
    sx = -1 if x < 0 else 1
    for sz in [-1, 1]:
        walls[(x, 1, sz * 3)] = 1
        off, _, x_crest, x_foot, x_gore, x_taper_end, x_return_end = q_st[(sx, sz)]
        if x_gore <= a <= x_taper_end:
            rc = r_aux_curb
            walls[(x, 1, sz * rc)] = 1
            if noise_fence == 1:
                fences[(x, 1, sz * (rc + dam_berm))] = 1 if (x % 6 == 0) else 0
            if lighting == 1 and x % 8 == 0:
                berm_torches[(x, 1, sz * (rc + 1))] = 1
        elif x_taper_end < a <= x_return_end:
            q = float(a - x_taper_end) / 20.0
            s = q * q * (3.0 - 2.0 * q)
            rc = int(round(r_aux_curb + (r_hwy_curb - r_aux_curb) * s))
            walls[(x, 1, sz * rc)] = 1
            if noise_fence == 1:
                fences[(x, 1, sz * (rc + dam_berm))] = 0
            if lighting == 1 and x % 8 == 0:
                berm_torches[(x, 1, sz * (rc + 1))] = 1
            if a < x_return_end:
                qn = float(a + 1 - x_taper_end) / 20.0
                sn = qn * qn * (3.0 - 2.0 * qn)
                rcn = int(round(r_aux_curb + (r_hwy_curb - r_aux_curb) * sn))
                if rcn != rc:
                    walls[(x, 1, sz * rcn)] = 1
                    if noise_fence == 1:
                        fences[(x, 1, sz * (rcn + dam_berm))] = 0
        else:
            in_gore = False
            if x_foot <= a < x_gore:
                _, zc = ramp_profile(a, hwy_lanes, cross_lanes, ramp_lanes, ramp_style, ramp_grade, taper_len, clearance, off)
                if int(round(zc)) - (w_ramp - 1) - r_out_stripe <= 5:
                    in_gore = True
            if not in_gore:
                walls[(x, 1, sz * r_hwy_curb)] = 1
                if a > x_return_end:
                    if noise_fence == 1:
                        fences[(x, 1, sz * (r_hwy_curb + dam_berm))] = 1 if (x % 6 == 0) else 0
                    if lighting == 1 and x % 8 == 0:
                        berm_torches[(x, 1, sz * (r_hwy_curb + 1))] = 1
                elif a <= x_foot and ramp_style == 1 and lighting == 1 and x % 8 == 0:
                    berm_torches[(x, 1, sz * (r_hwy_curb + 1))] = 1

# 2. Crossroad (Bundesstrasse) guardrails ONLY — NO iron_bars noise fence on Bundesstrasse approaches!
z_int_lo = z_ramp - w_ramp + 1
z_int_hi = z_ramp + w_ramp - 1

for z in range(-cross_half, cross_half + 1):
    a = abs(z)
    h = cross_y_at(z, hwy_lanes, ramp_lanes, ramp_style, cross_approach, clearance, cross_north_y, cross_south_y)
    in_int = (z_int_lo <= a <= z_int_hi)
    on_bridge = (a <= z_bridge)
    for sx in [-1, 1]:
        if on_bridge:
            walls[(sx * r_cross_curb, deck_h + 1, z)] = 1
        elif not in_int:
            cx = sx * r_cross_curb
            walls[(cx, h + 1, z)] = 1
            if a < cross_half:
                hn = cross_y_at(z + (1 if z >= 0 else -1), hwy_lanes, ramp_lanes, ramp_style, cross_approach, clearance, cross_north_y, cross_south_y)
                if hn != h:
                    walls[(cx, max(h, hn) + 1, z)] = 1
            if lighting == 1 and a > z_int_hi + 1 and z % 8 == 0:
                berm_torches[(sx * (r_cross_curb + 1), h + 1, z)] = 1

# 3. Slip ramp guardrails & highway-only perimeter acoustic fence along all 4 Autobahn ramps
for sx, sz, off in quads:
    _, _, x_crest, x_foot, x_gore, _, _ = q_st[(sx, sz)]
    prev_zi = None
    prev_h = None
    for a in range(r_cross_curb + 1, x_gore):
        h, zc = ramp_profile(a, hwy_lanes, cross_lanes, ramp_lanes, ramp_style, ramp_grade, taper_len, clearance, off)
        zi = int(round(zc))
        x = sx * a
        z_in_stripe = zi - (w_ramp - 1)
        in_gore = (h == 0 and a >= x_foot and (z_in_stripe - r_out_stripe <= 5))

        zo = sz * (zi + w_ramp)
        walls[(x, h + 1, zo)] = 1
        if prev_zi is not None and prev_zi != zi:
            walls[(x, h + 1, sz * (prev_zi + w_ramp))] = 1
        if prev_h is not None and prev_h != h:
            walls[(x, max(h, prev_h) + 1, zo)] = 1

        # Highway acoustic fence runs along the Autobahn slip ramps, terminating cleanly at a post before the Bundesstrasse
        if noise_fence == 1 and a >= r_cross_curb + dam_berm + 1:
            fz = sz * (zi + w_ramp + dam_berm)
            fences[(x, h + 1, fz)] = 1 if (a % 6 == 0 or a == r_cross_curb + dam_berm + 1) else 0
            if prev_zi is not None and prev_zi != zi:
                fences[(x, h + 1, sz * (prev_zi + w_ramp + dam_berm))] = 0

        if lighting == 1 and a >= r_cross_curb + 2 and a % 8 == 0:
            berm_torches[(x, h + 1, sz * (zi + w_ramp + 1))] = 1

        if not in_gore:
            z_in = zi - w_ramp
            if h > 0 or z_in > r_hwy_curb:
                walls[(x, h + 1, sz * z_in)] = 1
                if prev_zi is not None and prev_zi != zi and (prev_zi - w_ramp > r_hwy_curb or h > 0):
                    walls[(x, h + 1, sz * (prev_zi - w_ramp))] = 1
                if prev_h is not None and prev_h != h:
                    walls[(x, max(h, prev_h) + 1, sz * z_in)] = 1

        prev_zi = zi
        prev_h = h

    walls[(sx * r_cross_curb, deck_h + 1, sz * (z_ramp + w_ramp))] = 1
    walls[(sx * r_cross_curb, deck_h + 1, sz * (z_ramp - w_ramp))] = 1

# 4. Emit connected stone_brick_wall blockstates
for (x, y, z) in walls:
    sides = []
    for dx, dz, dname in DIRS4:
        nb = (x + dx, y, z + dz)
        if nb in walls or blocks_map.get(nb) == deck:
            sides.append(dname + "=low")
        else:
            sides.append(dname + "=none")
    ew = ("east=low" in sides and "west=low" in sides and "north=none" in sides and "south=none" in sides)
    ns = ("north=low" in sides and "south=low" in sides and "east=none" in sides and "west=none" in sides)
    has_above = (x, y + 1, z) in walls
    up = "false" if ((ew or ns) and not has_above) else "true"
    sides.append("up=" + up)
    set_b(x, y, z, "minecraft:stone_brick_wall[" + ",".join(sides) + "]")

# 5. Emit connected highway perimeter fence (smooth_stone sill + posts + connected iron_bars)
for (x, y, z), is_post in fences.items():
    set_b(x, y, z, deck)
    sides = []
    for dx, dz, dname in DIRS4:
        found = False
        for dy in [0, -1, 1]:
            if (x + dx, y + dy, z + dz) in fences:
                found = True
                break
        if found:
            sides.append(dname + "=true")
    if is_post == 1 or len(sides) != 2:
        set_b(x, y + 1, z, deck)
        set_b(x, y + 2, z, deck)
    else:
        bar_state = "minecraft:iron_bars[" + ",".join(sides) + "]"
        set_b(x, y + 1, z, bar_state)
        set_b(x, y + 2, z, bar_state)

# 6. Complete off-railing lighting (median, safety-lane edge, crossroad inner curb, ramps, under-bridge, cavities)
if lighting == 1:
    # Single median torch row on dirt (Z=0, Y=1) every 8 blocks
    for x in range(-hwy_half + 4, hwy_half - 3, 8):
        if blocks_map.get((x, 1, 0)) is None and blocks_map.get((x, 0, 0)) is not None:
            set_b(x, 1, 0, torch_block)

    # Highway inner & outer edge torches (standing at Y=1 on inner stripe |Z|=4 and outer safety edge, every 8 blocks)
    for x in range(-hwy_half + 4, hwy_half - 3, 8):
        a = abs(x)
        sx = -1 if x < 0 else 1
        for sz in [-1, 1]:
            # Inner solid white stripe (|Z| = 4, inside median guardrail -> lights inner + middle lanes!)
            if blocks_map.get((x, 1, sz * 4)) is None and blocks_map.get((x, 0, sz * 4)) is not None:
                set_b(x, 1, sz * 4, torch_block)
            off, _, _, x_foot, x_gore, x_taper_end, x_return_end = q_st[(sx, sz)]
            if hwy_lanes >= 4 and blocks_map.get((x, 1, sz * r_out_stripe)) is None and blocks_map.get((x, 0, sz * r_out_stripe)) is not None:
                set_b(x, 1, sz * r_out_stripe, torch_block)
            if x_gore <= a <= x_taper_end:
                tz = sz * (r_aux_curb - 1)
            elif x_foot <= a < x_gore:
                tz = sz * r_out_stripe
            else:
                tz = sz * (r_hwy_curb - 1)
            if blocks_map.get((x, 1, tz)) is None and blocks_map.get((x, 0, tz)) is not None:
                set_b(x, 1, tz, torch_block)

    # Outer flat dirt berm torches (NEVER on top of railings!)
    for (x, y, z) in berm_torches:
        if blocks_map.get((x, y, z)) is None and blocks_map.get((x, y - 1, z)) == verge:
            set_b(x, y, z, torch_block)

    # Crossroad & bridge deck lighting: torches along inner edge of curb (including intersection corners!)
    for z in range(-cross_half + 4, cross_half - 3, 6):
        a = abs(z)
        if z_int_lo <= a <= z_int_hi:
            continue
        h = cross_y_at(z, hwy_lanes, ramp_lanes, ramp_style, cross_approach, clearance, cross_north_y, cross_south_y)
        for sx in [-1, 1]:
            tx = sx * (r_cross_curb - 1)
            if blocks_map.get((tx, h + 1, z)) is None and blocks_map.get((tx, h, z)) is not None:
                set_b(tx, h + 1, z, torch_block)
    for sz in [-1, 1]:
        for iz in [sz * (z_int_lo - 1), sz * (z_int_hi + 1)]:
            for sx in [-1, 1]:
                tx = sx * (r_cross_curb - 1)
                if blocks_map.get((tx, deck_h + 1, iz)) is None and blocks_map.get((tx, deck_h, iz)) is not None:
                    set_b(tx, deck_h + 1, iz, torch_block)

    # Under-bridge median torches (at ground Y=1)
    for sx in [-1, 1]:
        for sz in [-1, 1]:
            for bx in [0, sx * 5]:
                if blocks_map.get((bx, 1, sz * 2)) is None and blocks_map.get((bx, 0, sz * 2)) == verge:
                    set_b(bx, 1, sz * 2, torch_block)

    # Hollow bank cavity floor lighting (grid of torches at Y=0 inside sealed cavities)
    for x in range(-hwy_half + 6, hwy_half - 5, 10):
        for z in range(-cross_half + 6, cross_half - 5, 10):
            if blocks_map.get((x, -1, z)) == subbase and blocks_map.get((x, 0, z)) is None:
                has_roof = False
                for ry in range(2, deck_h + 1):
                    if blocks_map.get((x, ry, z)) is not None:
                        has_roof = True
                        break
                if has_roof:
                    set_b(x, 0, z, torch_block)
