# Shared geometry helpers for DiamondFlex (Vitruvius Python sandbox safe).
import math

DIRS4 = [(1, 0, "east"), (-1, 0, "west"), (0, 1, "south"), (0, -1, "north")]
NEAR8 = [(1, 0), (-1, 0), (0, 1), (0, -1), (1, 1), (1, -1), (-1, 1), (-1, -1)]

def hwy_metrics(hwy_lanes):
    # Autobahn mainline: inner white stripe flush with median curb (r=4),
    # driving lanes + 4/4 dashes, outer white stripe (r_out_stripe),
    # 3-block emergency safety lane (Standstreifen), then outer curb (r_curb).
    r_out_stripe = 4 + 4 * hwy_lanes
    r_curb = r_out_stripe + 4
    r_verge = r_curb + 3
    return r_out_stripe, r_curb, r_verge

def cross_metrics(cross_lanes):
    # Bundesstrasse / arterial: white outer stripe directly adjacent to gutter/curb.
    r_stripe = 4 * cross_lanes
    r_curb = r_stripe + 1
    return r_stripe, r_curb

def ramp_metrics(hwy_lanes, ramp_lanes, ramp_style):
    r_out_stripe, r_hwy_curb, _ = hwy_metrics(hwy_lanes)
    # 1L: 3w lane + inner/outer white stripes (±2) + curbs (±3) = 7w total
    # 2L: 3w+1w+3w lanes + inner/outer white stripes (±4) + curbs (±5) = 11w total
    w_ramp = 3 if ramp_lanes == 1 else 5
    # Tight Urban: retaining wall sits 2 blocks behind highway curb (1 block pilaster relief + wall face)
    # Sloped Embankment: room for 1:1 slope + 2-block berm
    ramp_gap = 2 if ramp_style == 0 else 13
    z_ramp = r_hwy_curb + ramp_gap + w_ramp
    z_bridge = r_hwy_curb + ramp_gap - 1
    # At gore merge, ramp inner stripe (-(w_ramp - 1)) aligns cleanly with r_out_stripe
    z_merge = r_out_stripe + (w_ramp - 1)
    # Smooth, long S-curve transition
    shift_len = 44 if ramp_style == 0 else 64
    return w_ramp, ramp_gap, z_ramp, z_bridge, z_merge, shift_len

def quad_stations(hwy_lanes, cross_lanes, ramp_lanes, ramp_style, ramp_grade, taper_len, clearance, offset):
    _, r_cross_curb = cross_metrics(cross_lanes)
    _, _, _, _, _, shift_len = ramp_metrics(hwy_lanes, ramp_lanes, ramp_style)
    deck_h = clearance + 3
    x_crest = r_cross_curb + 20 + offset
    climb_len = deck_h * ramp_grade
    x_foot = x_crest + climb_len
    x_gore = x_foot + shift_len
    x_taper_end = x_gore + taper_len
    x_return_end = x_taper_end + 20
    return deck_h, x_crest, x_foot, x_gore, x_taper_end, x_return_end

def hwy_half_len(hwy_lanes, cross_lanes, ramp_lanes, ramp_style, ramp_grade, taper_len, hwy_stub, clearance, sw_off, se_on, ne_off, nw_on):
    best = 0
    for off in [sw_off, se_on, ne_off, nw_on]:
        _, _, _, _, _, x_ret = quad_stations(hwy_lanes, cross_lanes, ramp_lanes, ramp_style, ramp_grade, taper_len, clearance, off)
        if x_ret > best:
            best = x_ret
    return best + hwy_stub

def cross_half_len(hwy_lanes, ramp_lanes, ramp_style, cross_approach, clearance, cross_north_y=0, cross_south_y=0):
    w_ramp, _, z_ramp, _, _, _ = ramp_metrics(hwy_lanes, ramp_lanes, ramp_style)
    deck_h = clearance + 3
    z_int_outer = z_ramp + w_ramp
    if cross_approach == 1:
        return z_int_outer + 24
    max_dy = max(abs(deck_h - cross_north_y), abs(deck_h - cross_south_y))
    return z_int_outer + 10 + max_dy * 12 + 18

def cross_y_at(z, hwy_lanes, ramp_lanes, ramp_style, cross_approach, clearance, cross_north_y=0, cross_south_y=0):
    w_ramp, _, z_ramp, _, _, _ = ramp_metrics(hwy_lanes, ramp_lanes, ramp_style)
    deck_h = clearance + 3
    if cross_approach == 1:
        return deck_h
    target = cross_north_y if z < 0 else cross_south_y
    z_crest = z_ramp + w_ramp + 10
    a = abs(z)
    if a <= z_crest or target == deck_h:
        return deck_h
    steps = (a - z_crest) // 12
    if target < deck_h:
        return max(target, deck_h - steps)
    return min(target, deck_h + steps)

def ramp_profile(a, hwy_lanes, cross_lanes, ramp_lanes, ramp_style, ramp_grade, taper_len, clearance, offset):
    _, _, z_ramp, _, z_merge, shift_len = ramp_metrics(hwy_lanes, ramp_lanes, ramp_style)
    deck_h, x_crest, x_foot, x_gore, _, _ = quad_stations(hwy_lanes, cross_lanes, ramp_lanes, ramp_style, ramp_grade, taper_len, clearance, offset)
    if a <= x_crest:
        return deck_h, float(z_ramp)
    if a <= x_foot:
        h = max(0, deck_h - (a - x_crest) // ramp_grade)
        return h, float(z_ramp)
    t = min(1.0, max(0.0, float(a - x_foot) / float(shift_len)))
    s = t * t * t * (t * (t * 6.0 - 15.0) + 10.0)
    zc = z_ramp + (z_merge - z_ramp) * s
    return 0, zc

def curb_stair(face):
    return "minecraft:stone_brick_stairs[facing=" + face + ",half=bottom,shape=straight]"

def lip_stair(face):
    return "minecraft:cobblestone_stairs[facing=" + face + ",half=top,shape=straight]"
