# Four parallel slip ramps (SW_Off, SE_On, NE_Off, NW_On) with smooth continuous S-curves & gutter curbs.
r_out_stripe, r_hwy_curb, r_hwy_verge = hwy_metrics(hwy_lanes)
r_cross_stripe, r_cross_curb = cross_metrics(cross_lanes)
w_ramp, ramp_gap, z_ramp, z_bridge, z_merge, shift_len = ramp_metrics(hwy_lanes, ramp_lanes, ramp_style)

quads = [
    (-1, 1, sw_off, True),
    (1, 1, se_on, False),
    (1, -1, ne_off, True),
    (-1, -1, nw_on, False),
]

for sx, sz, off, is_off in quads:
    deck_h, x_crest, x_foot, x_gore, x_taper_end, x_return_end = quad_stations(
        hwy_lanes, cross_lanes, ramp_lanes, ramp_style, ramp_grade, taper_len, clearance, off
    )
    out_face = "south" if sz > 0 else "north"
    in_face = "north" if sz > 0 else "south"

    for a in range(r_cross_curb + 1, x_gore):
        h, zc = ramp_profile(a, hwy_lanes, cross_lanes, ramp_lanes, ramp_style, ramp_grade, taper_len, clearance, off)
        zi = int(round(zc))
        x = sx * a
        z_in_stripe = zi - (w_ramp - 1)
        in_painted_gore = (h == 0 and a >= x_foot and (z_in_stripe - r_out_stripe <= 5))

        for d in range(-w_ramp, w_ramp + 1):
            r = zi + d
            # Never overwrite mainline through lanes or inner painted gore area
            if h == 0 and r <= r_out_stripe:
                continue
            if in_painted_gore and d < -(w_ramp - 1):
                continue
            if h == 0 and (not in_painted_gore) and r <= r_hwy_curb:
                continue

            if d == w_ramp:
                m = curb_stair(out_face)
            elif d == -w_ramp:
                m = curb_stair(in_face)
            elif abs(d) == w_ramp - 1:
                # White edge stripe directly adjacent to gutter stair (zero basalt gap!)
                m = marking
            elif is_off and a == r_cross_curb + 1 and abs(d) <= w_ramp - 1:
                # Crisp white stop bar before entering the crossroad intersection
                m = marking
            elif ramp_lanes == 2 and d == 0:
                m = marking if (a % 8 < 4) else pavement
            else:
                m = pavement

            z = sz * r
            geo.set(x, h - 1, z, subbase)
            geo.set(x, h, z, m)
            geo.set(x, h + 1, z, "minecraft:air")

        # Add flat outer berm along the S-curve ground section (Y=0) so the perimeter fence sits cleanly
        if h == 0:
            r_out_curb = zi + w_ramp
            for r in range(r_out_curb + 1, r_out_curb + dam_berm + 2):
                geo.set(x, -1, sz * r, subbase)
                geo.set(x, 0, sz * r, verge)
