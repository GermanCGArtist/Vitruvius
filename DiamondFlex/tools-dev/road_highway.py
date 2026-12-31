# Mainline straight Autobahn along X at Y=0 with 3-block emergency safety lane (Standstreifen),
# long decel/accel tapers, and clean gore chevron wedges.
r_out_stripe, r_hwy_curb, r_hwy_verge = hwy_metrics(hwy_lanes)
w_ramp, ramp_gap, z_ramp, z_bridge, z_merge, shift_len = ramp_metrics(hwy_lanes, ramp_lanes, ramp_style)
hwy_half = hwy_half_len(hwy_lanes, cross_lanes, ramp_lanes, ramp_style, ramp_grade, taper_len, hwy_stub, clearance, sw_off, se_on, ne_off, nw_on)

q_info = {}
for sx in [-1, 1]:
    for sz in [-1, 1]:
        if sx == -1 and sz == 1:
            off = sw_off
            is_off = True
        elif sx == 1 and sz == 1:
            off = se_on
            is_off = False
        elif sx == 1 and sz == -1:
            off = ne_off
            is_off = True
        else:
            off = nw_on
            is_off = False
        st = quad_stations(hwy_lanes, cross_lanes, ramp_lanes, ramp_style, ramp_grade, taper_len, clearance, off)
        q_info[(sx, sz)] = (off, is_off, st[0], st[1], st[2], st[3], st[4], st[5])

# Auxiliary lane outer curb (keeps 1-lane decel/accel + outer stripe flush with curb)
r_aux_curb = z_merge + w_ramp
r_aux_stripe = r_aux_curb - 1

for x in range(-hwy_half, hwy_half + 1):
    a = abs(x)
    sx = -1 if x < 0 else 1
    # Central dirt median (|Z| <= 2)
    for z in range(-2, 3):
        geo.set(x, -1, z, subbase)
        geo.set(x, 0, z, verge)
    for sz in [-1, 1]:
        off, is_off, deck_h, x_crest, x_foot, x_gore, x_taper_end, x_return_end = q_info[(sx, sz)]
        # Inner gutter curb (r=3), inner solid stripe directly adjacent (r=4), through lanes (r=5..r_out_stripe-1)
        geo.set(x, -1, sz * 3, subbase)
        geo.set(x, 0, sz * 3, curb_stair("north" if sz > 0 else "south"))
        geo.set(x, -1, sz * 4, subbase)
        geo.set(x, 0, sz * 4, marking)
        for r in range(5, r_out_stripe):
            is_div = ((r - 4) % 4 == 0)
            m = marking if (is_div and (x % 8 < 4)) else pavement
            geo.set(x, -1, sz * r, subbase)
            geo.set(x, 0, sz * r, m)

        out_face = "south" if sz > 0 else "north"

        # Outer region (r >= r_out_stripe)
        if x_gore <= a <= x_taper_end:
            # Long auxiliary deceleration / acceleration lane (replaces safety shoulder inside merge/diverge zone)
            geo.set(x, -1, sz * r_out_stripe, subbase)
            geo.set(x, 0, sz * r_out_stripe, marking if (x % 4 < 2) else pavement)
            for r in range(r_out_stripe + 1, r_aux_curb + 1):
                if r == r_aux_curb:
                    m = curb_stair(out_face)
                elif r == r_aux_stripe:
                    m = marking
                elif ramp_lanes == 2 and r == r_out_stripe + 4:
                    m = marking if (x % 8 < 4) else pavement
                else:
                    m = pavement
                geo.set(x, -1, sz * r, subbase)
                geo.set(x, 0, sz * r, m)
            for r in range(r_aux_curb + 1, r_aux_curb + dam_berm + 2):
                geo.set(x, -1, sz * r, subbase)
                geo.set(x, 0, sz * r, verge)
        elif x_taper_end < a <= x_return_end:
            # 20-block smooth transition from auxiliary lane back to standard 3-block safety lane + curb
            q = float(a - x_taper_end) / 20.0
            s = q * q * (3.0 - 2.0 * q)
            r_curb_a = int(round(r_aux_curb + (r_hwy_curb - r_aux_curb) * s))
            r_stripe_a = int(round(r_aux_stripe + (r_out_stripe - r_aux_stripe) * s))
            for r in range(r_out_stripe, r_curb_a + 1):
                if r == r_curb_a:
                    m = curb_stair(out_face)
                elif r == r_stripe_a:
                    m = marking
                elif r == r_out_stripe and r_stripe_a > r_out_stripe + 1:
                    m = marking if (x % 4 < 2) else pavement
                else:
                    m = pavement
                geo.set(x, -1, sz * r, subbase)
                geo.set(x, 0, sz * r, m)
            for r in range(r_curb_a + 1, r_curb_a + dam_berm + 2):
                geo.set(x, -1, sz * r, subbase)
                geo.set(x, 0, sz * r, verge)
        else:
            # Standard Autobahn outer solid stripe + 3-block emergency safety lane (Standstreifen) + outer gutter curb
            geo.set(x, -1, sz * r_out_stripe, subbase)
            geo.set(x, 0, sz * r_out_stripe, marking)
            for r in range(r_out_stripe + 1, r_hwy_curb):
                geo.set(x, -1, sz * r, subbase)
                geo.set(x, 0, sz * r, pavement)

            # Check if inside the painted gore wedge (clean transition where ramp peels away)
            in_painted_gore = False
            if x_foot <= a < x_gore:
                _, zc = ramp_profile(a, hwy_lanes, cross_lanes, ramp_lanes, ramp_style, ramp_grade, taper_len, clearance, off)
                z_in_stripe = int(round(zc)) - (w_ramp - 1)
                if z_in_stripe - r_out_stripe <= 5:
                    in_painted_gore = True
                    for r in range(r_out_stripe + 1, z_in_stripe):
                        chev = ((a - r) % 5 == 0) if is_off else ((a + r) % 5 == 0)
                        geo.set(x, -1, sz * r, subbase)
                        geo.set(x, 0, sz * r, marking if (chev and z_in_stripe - r_out_stripe >= 2) else pavement)
            if not in_painted_gore:
                geo.set(x, -1, sz * r_hwy_curb, subbase)
                geo.set(x, 0, sz * r_hwy_curb, curb_stair(out_face))
                if a <= x_foot:
                    verge_hi = r_hwy_curb + max(1, ramp_gap - 1)
                else:
                    verge_hi = r_hwy_curb + dam_berm + 1
                for r in range(r_hwy_curb + 1, verge_hi + 1):
                    geo.set(x, -1, sz * r, subbase)
                    geo.set(x, 0, sz * r, verge)
