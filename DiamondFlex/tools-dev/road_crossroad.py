# Perpendicular urban arterial / Bundesstrasse crossroad along Z, bridging over X at Y=deck_h.
r_cross_stripe, r_cross_curb = cross_metrics(cross_lanes)
w_ramp, ramp_gap, z_ramp, z_bridge, z_merge, shift_len = ramp_metrics(hwy_lanes, ramp_lanes, ramp_style)
deck_h = clearance + 3
cross_half = cross_half_len(hwy_lanes, ramp_lanes, ramp_style, cross_approach, clearance, cross_north_y, cross_south_y)

# Intersection Z-bands where the 4 parallel slip ramps meet the crossroad at Y=deck_h
z_int_lo = z_ramp - w_ramp + 1
z_int_hi = z_ramp + w_ramp - 1

for z in range(-cross_half, cross_half + 1):
    a = abs(z)
    h = cross_y_at(z, hwy_lanes, ramp_lanes, ramp_style, cross_approach, clearance, cross_north_y, cross_south_y)
    on_bridge = (a <= z_bridge)
    in_int = (z_int_lo <= a <= z_int_hi)
    under = deck if on_bridge else subbase

    for x in range(-r_cross_curb, r_cross_curb + 1):
        ax = abs(x)
        if ax == r_cross_curb:
            if in_int:
                m = pavement
            else:
                m = curb_stair("east" if x > 0 else "west")
        elif ax == r_cross_stripe:
            m = pavement if in_int else marking
        elif x == 0:
            if in_int:
                m = pavement
            else:
                m = marking if (cross_lanes == 2 or (z % 8 < 4)) else pavement
        elif cross_lanes == 2 and ax == 4:
            m = pavement if in_int else (marking if (z % 8 < 4) else pavement)
        else:
            m = pavement

        geo.set(x, h - 1, z, under)
        geo.set(x, h, z, m)
