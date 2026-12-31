# Optional Heavymatic trench DIG, headroom CLEAR, and foundation PROTECT boxes + disjoint component grouping.
r_out_stripe, r_hwy_curb, r_hwy_verge = hwy_metrics(hwy_lanes)
r_cross_stripe, r_cross_curb = cross_metrics(cross_lanes)
w_ramp, ramp_gap, z_ramp, z_bridge, z_merge, shift_len = ramp_metrics(hwy_lanes, ramp_lanes, ramp_style)
deck_h = clearance + 3
hwy_half = hwy_half_len(hwy_lanes, cross_lanes, ramp_lanes, ramp_style, ramp_grade, taper_len, hwy_stub, clearance, sw_off, se_on, ne_off, nw_on)
cross_half = cross_half_len(hwy_lanes, ramp_lanes, ramp_style, cross_approach, clearance, cross_north_y, cross_south_y)

# Copy incoming geometry and track road levels, structural floors, and fence columns
road_levels = {}
col_min_y = {}
col_max_y = {}
fence_cols = {}
for x, y, z, m in geo1.blocks():
    if m == "minecraft:air":
        continue
    geo.set(x, y, z, m)
    col = (x, z)
    if m == pavement or m == marking:
        if col not in road_levels:
            road_levels[col] = []
        if y not in road_levels[col]:
            road_levels[col].append(y)
    if m != "minecraft:torch" and "wall_torch" not in m:
        if col not in col_min_y or y < col_min_y[col]:
            col_min_y[col] = y
        if col not in col_max_y or y > col_max_y[col]:
            col_max_y[col] = y
    if "iron_bars" in m:
        # Fence sill sits 1 block below lowest iron_bars (so road/berm height h = y - 2)
        if col not in fence_cols or y - 2 < fence_cols[col]:
            fence_cols[col] = y - 2

# Helper to query natural ground Y (live terrain if loaded, else fallback trench_top)
def surface_ground(x, z):
    g = trench_top
    if terrain.has_data and terrain.loaded(x, z):
        actual = terrain.solid_y(x, z)
        if actual is not None:
            g = actual
    return g

# 1. Emit coalesced Heavymatic DIG (flared trench), CLEAR (headroom), and PROTECT (foundation) regions
if heavymatics == 1 and draft == 0:
    rows = {}

    def add_row(role, lo, hi, x, z):
        if lo > hi:
            return
        key = (role, lo, hi, z)
        if key not in rows:
            rows[key] = []
        rows[key].append(x)

    # 1a. Roadbed foundation PROTECT and driving headroom CLEAR
    for col in road_levels:
        x, z = col
        ys = sorted(road_levels[col])
        add_row("PROTECT", -1, -1, x, z)
        for idx in range(len(ys)):
            y0 = ys[idx]
            hi = y0 + clearance
            if idx + 1 < len(ys):
                hi = min(hi, ys[idx + 1] - 2)
            if hi >= y0 + 1:
                add_row("CLEAR", y0 + 1, hi, x, z)

    # 1b. Highway & climbing-ramp trench excavation (Earthworks/DIG), including outer perimeter fences!
    if trench == 1:
        # Map every column inside the Autobahn + climbing ramps + berms + perimeter fences to its trench floor height
        trench_floor = {}

        # Highway mainline + safety lane + median + retaining wall bay (|Z| <= z_bridge, flat at Y = 0)
        for x in range(-hwy_half, hwy_half + 1):
            for z in range(-z_bridge, z_bridge + 1):
                trench_floor[(x, z)] = 0

        # Highway outer approaches & auxiliary taper zones + fences (Y = 0)
        quads = [
            (-1, 1, sw_off),
            (1, 1, se_on),
            (1, -1, ne_off),
            (-1, -1, nw_on),
        ]
        r_aux_curb = z_merge + w_ramp
        for sx, sz, off in quads:
            _, x_crest, x_foot, x_gore, x_taper_end, x_return_end = quad_stations(
                hwy_lanes, cross_lanes, ramp_lanes, ramp_style, ramp_grade, taper_len, clearance, off
            )
            # Climbing ramp + S-curve + flat berm + outer perimeter fence: trench floor rises with ramp height h!
            for a in range(r_cross_curb + 1, x_gore):
                h, zc = ramp_profile(a, hwy_lanes, cross_lanes, ramp_lanes, ramp_style, ramp_grade, taper_len, clearance, off)
                zi = int(round(zc))
                x = sx * a
                # Cover from inner ramp edge all the way through outer curb + flat berm + perimeter fence!
                r_lo = max(z_bridge + 1, zi - w_ramp) if h > 0 else (r_out_stripe + 1)
                r_hi = zi + w_ramp + dam_berm + (1 if noise_fence == 1 else 0)
                for r in range(r_lo, r_hi + 1):
                    col = (x, sz * r)
                    if col not in trench_floor or h < trench_floor[col]:
                        trench_floor[col] = h
            # Ground-level auxiliary lane, return taper, and highway stub + perimeter fence (Y = 0)
            for a in range(x_gore, hwy_half + 1):
                x = sx * a
                if a <= x_taper_end:
                    rc = r_aux_curb
                elif a <= x_return_end:
                    q = float(a - x_taper_end) / 20.0
                    s = q * q * (3.0 - 2.0 * q)
                    rc = int(round(r_aux_curb + (r_hwy_curb - r_aux_curb) * s))
                else:
                    rc = r_hwy_curb
                r_hi = rc + dam_berm + (1 if noise_fence == 1 else 0)
                for r in range(z_bridge + 1, r_hi + 1):
                    trench_floor[(x, sz * r)] = 0

        # Ensure every actual iron_bars fence column is included at its exact sill height
        for col in fence_cols:
            fh = max(0, fence_cols[col])
            if col not in trench_floor or fh < trench_floor[col]:
                trench_floor[col] = fh

        # Also include the two crossroad intersection pads at Y = deck_h if ground > deck_h
        for z in range(-cross_half, cross_half + 1):
            a = abs(z)
            if a <= z_bridge:
                continue
            ch = cross_y_at(z, hwy_lanes, ramp_lanes, ramp_style, cross_approach, clearance, cross_north_y, cross_south_y)
            for x in range(-(r_cross_curb + dam_berm), r_cross_curb + dam_berm + 1):
                col = (x, z)
                if col not in trench_floor or ch < trench_floor[col]:
                    trench_floor[col] = ch

        # Propagate flared 1:1 cut slopes outward from the trench perimeter (with trench_bench flat margin
        # and a 2-block safety bench every 8 vertical lifts, matching CloverFlex/tools-dev/trench.py!)
        cuts = dict(trench_floor)
        front = {}
        for col in trench_floor:
            x, z = col
            h = trench_floor[col]
            for dx, dz in NEAR8:
                nb = (x + dx, z + dz)
                if nb not in trench_floor:
                    front[col] = h
                    break

        max_steps = max(4, trench_top + 2 * (trench_top // 8) + trench_bench + 4)
        for step in range(1, max_steps + 1):
            if len(front) == 0:
                break
            nxt = {}
            rise = 1 if (step > trench_bench and (step - trench_bench - 1) % 10 < 8) else 0
            for col in front:
                x, z = col
                h = front[col] + rise
                for dx, dz in NEAR8:
                    nx = x + dx
                    nz = z + dz
                    if abs(nx) > hwy_half + 32 or abs(nz) > cross_half + 32:
                        continue
                    k = (nx, nz)
                    if k in trench_floor:
                        continue
                    g = surface_ground(nx, nz)
                    if h <= g and (k not in cuts or h < cuts[k]):
                        cuts[k] = h
                        nxt[k] = h
            front = nxt

        # Emit DIG spans from cut floor up to natural ground surface (clipping below bridge deck if stacked!)
        for col in cuts:
            x, z = col
            lo = cuts[col]
            g = surface_ground(x, z)
            if lo > g:
                continue
            # Under the overpass bridge (|X| <= r_cross_curb and |Z| <= z_bridge), dig up to deck soffit (deck_h - 3)
            # so DIG never cuts through the bridge deck itself!
            if abs(x) <= r_cross_curb and abs(z) <= z_bridge:
                hi = min(g, deck_h - 3)
            else:
                hi = g
            # If column is inside the highway/ramp footprint, dig down to subbase (lo - 1) where needed
            dig_lo = lo - 1 if (col in trench_floor and lo == 0) else lo
            if dig_lo <= hi:
                add_row("DIG", dig_lo, hi, x, z)

    # Coalesce horizontal X runs and adjacent Z rows into compact Heavymatic role_box volumes
    spans = {}
    for key in sorted(rows):
        role, lo, hi, z = key
        xs = sorted(rows[key])
        start = xs[0]
        last = start
        for x in xs + [xs[-1] + 2]:
            if x > last + 1:
                k = (role, lo, hi, start, last)
                if k in spans:
                    first, end = spans[k]
                    if end + 1 == z:
                        spans[k] = (first, z)
                    else:
                        geo.role_box(start, lo, first, last, hi, end, role, "Earthworks/" + role)
                        spans[k] = (z, z)
                else:
                    spans[k] = (z, z)
                start = x
            last = x
    for k in spans:
        role, lo, hi, start, last = k
        first, end = spans[k]
        geo.role_box(start, lo, first, last, hi, end, role, "Earthworks/" + role)

# 2. Disjoint primary component path per emitted block (exact union with geo.blocks())
paths = {}
for x, y, z, m in geo.blocks():
    if m not in paths:
        kind = m.split("[")[0].split(":")[-1]
        if m == pavement or m == marking:
            cat = "Roadway"
        elif kind in ["stone_brick_wall", "iron_bars", "stone_brick_stairs"]:
            cat = "Barriers"
        elif m == verge or m == subbase:
            cat = "Earthworks"
        elif kind in ["torch", "wall_torch"]:
            cat = "Lighting"
        else:
            cat = "Structure"
        paths[m] = cat + "/" + kind
    geo.add_to_group(paths[m], x, y, z)
