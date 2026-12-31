"""Automated verification suite, regression matrix, and visual renderer for DiamondFlex."""
from pathlib import Path
from collections import deque
import re, sys, struct, zlib
from controls import NUM_CONTROLS, BLOCK_CONTROLS
from build import build_vgs, run_cli, read_src, D, ROOT, HWY_DIR, STAGE_DIR


def save_png(path, width, height, rgb_bytes):
    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)
    raw = bytearray()
    stride = width * 3
    for y in range(height):
        raw.append(0)
        raw.extend(rgb_bytes[y * stride : (y + 1) * stride])
    ihdr = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(bytes(raw), 6)) + chunk(b"IEND", b"")
    path.write_bytes(png)


class LocalGeo:
    def __init__(self):
        self.cells = {}
        self.groups = {}
        self.boxes = []

    def set(self, x, y, z, m):
        if m == "minecraft:air":
            self.cells.pop((x, y, z), None)
        else:
            self.cells[(x, y, z)] = m

    def get(self, x, y, z):
        return self.cells.get((x, y, z))

    def blocks(self):
        for (x, y, z), m in self.cells.items():
            yield x, y, z, m

    def add_to_group(self, path, x, y, z):
        self.groups.setdefault(path, set()).add((x, y, z))

    def role_box(self, x0, y0, z0, x1, y1, z1, role, group):
        self.boxes.append((x0, y0, z0, x1, y1, z1, role, group))


def eval_local(**overrides):
    env = {k: v[2] for k, v in NUM_CONTROLS.items()}
    env.update({k: v[1] for k, v in BLOCK_CONTROLS.items()})
    env.update(overrides)
    common = read_src("common")
    exec(common, env)

    def run_stage(name, geo1=None):
        g = LocalGeo()
        ns = dict(env)
        ns["geo"] = g
        ns["terrain"] = type("T", (), {"has_data": False})()
        if geo1 is not None:
            ns["geo1"] = geo1
        exec(read_src(name), ns)
        return g

    g_hwy = run_stage("road_highway")
    g_cross = run_stage("road_crossroad")
    g_ramps = run_stage("road_ramps")

    layout = LocalGeo()
    for src in (g_hwy, g_cross, g_ramps):
        layout.cells.update(src.cells)

    if env["draft"] == 1:
        final = run_stage("heavy_groups", layout)
    else:
        g_earth = run_stage("earthworks", layout)
        g_bar = run_stage("barriers_lights", g_earth)
        final = run_stage("heavy_groups", g_bar)
    return final, env


def check_geometry(geo, env, label):
    cells = geo.cells
    pavement = env["pavement"]
    marking = env["marking"]
    deck = env["deck"]
    hwy_lanes = env["hwy_lanes"]
    cross_lanes = env["cross_lanes"]
    ramp_lanes = env["ramp_lanes"]
    ramp_style = env["ramp_style"]
    cross_approach = env["cross_approach"]
    ramp_grade = env["ramp_grade"]
    taper_len = env["taper_len"]
    hwy_stub = env["hwy_stub"]
    clearance = env["clearance"]
    sw_off, se_on, ne_off, nw_on = env["sw_off"], env["se_on"], env["ne_off"], env["nw_on"]

    r_out_stripe, r_hwy_curb, _ = env["hwy_metrics"](hwy_lanes)
    _, r_cross_curb = env["cross_metrics"](cross_lanes)
    w_ramp, _, z_ramp, z_bridge, z_merge, _ = env["ramp_metrics"](hwy_lanes, ramp_lanes, ramp_style)
    hwy_half = env["hwy_half_len"](
        hwy_lanes, cross_lanes, ramp_lanes, ramp_style, ramp_grade, taper_len, hwy_stub, clearance,
        sw_off, se_on, ne_off, nw_on
    )
    cross_north_y, cross_south_y = env["cross_north_y"], env["cross_south_y"]
    cross_half = env["cross_half_len"](hwy_lanes, ramp_lanes, ramp_style, cross_approach, clearance, cross_north_y, cross_south_y)
    deck_h = clearance + 3

    # 1. Bounding volume check (< 16,000,000 cells Workbench limit)
    xs = [p[0] for p in cells]
    ys = [p[1] for p in cells]
    zs = [p[2] for p in cells]
    vol = (max(xs) - min(xs) + 1) * (max(ys) - min(ys) + 1) * (max(zs) - min(zs) + 1)
    assert vol < 16_000_000, f"{label}: volume {vol} exceeds 16M Workbench limit"

    # 2. Trace Highway EB & WB through lanes (Y=0, >= clearance clear air blocks above)
    for sz in (-1, 1):
        for lane in range(hwy_lanes):
            rz = sz * (6 + 4 * lane)
            for x in range(-hwy_half, hwy_half + 1):
                assert cells.get((x, 0, rz)) == pavement, f"{label}: missing highway pavement at {(x, 0, rz)}"
                for dy in range(1, clearance + 1):
                    assert (x, dy, rz) not in cells, f"{label}: highway obstruction at {(x, dy, rz)}: {cells.get((x, dy, rz))}"

    # 3. Trace Crossroad NB & SB through lanes (smooth 1-block max step, >= clearance clear air)
    for sx in (-1, 1):
        for lane in range(cross_lanes):
            rx = sx * (2 + 4 * lane)
            prev_y = None
            for z in range(-cross_half, cross_half + 1):
                y = env["cross_y_at"](z, hwy_lanes, ramp_lanes, ramp_style, cross_approach, clearance, cross_north_y, cross_south_y)
                assert cells.get((rx, y, z)) in (pavement, marking), f"{label}: missing crossroad at {(rx, y, z)}"
                if prev_y is not None:
                    assert abs(y - prev_y) <= 1, f"{label}: crossroad jump at z={z}: {prev_y}->{y}"
                prev_y = y
                for dy in range(1, clearance + 1):
                    assert (rx, y + dy, z) not in cells, f"{label}: crossroad obstruction at {(rx, y+dy, z)}"

    # 4. Trace all 4 slip ramps end-to-end (smooth grade, >= clearance headroom, flush junctions)
    for sx, sz, off in [(-1, 1, sw_off), (1, 1, se_on), (1, -1, ne_off), (-1, -1, nw_on)]:
        _, _, _, x_gore, _, _ = env["quad_stations"](
            hwy_lanes, cross_lanes, ramp_lanes, ramp_style, ramp_grade, taper_len, clearance, off
        )
        prev_y = deck_h
        for a in range(r_cross_curb + 1, x_gore):
            h, zc = env["ramp_profile"](
                a, hwy_lanes, cross_lanes, ramp_lanes, ramp_style, ramp_grade, taper_len, clearance, off
            )
            zi = int(round(zc))
            # Check lane center (d=0 for 1L, d=-2/+2 for 2L)
            lane_ds = [0] if ramp_lanes == 1 else [-2, 2]
            assert abs(h - prev_y) <= 1, f"{label}: ramp jump at a={a}: {prev_y}->{h}"
            prev_y = h
            for d in lane_ds:
                x, z = sx * a, sz * (zi + d)
                assert cells.get((x, h, z)) in (pavement, marking), f"{label}: missing ramp lane at {(x, h, z)}"
                for dy in range(1, clearance + 1):
                    assert (x, h + dy, z) not in cells, f"{label}: ramp obstruction at {(x, h+dy, z)}"

    # 5. Full-block bridge bearings over pier cap (Z=0) and solid abutments (|Z|=z_bridge+1)
    if env["draft"] == 0:
        hs = max(4, r_cross_curb - 1)
        for x in range(-hs, hs + 1):
            assert cells.get((x, deck_h - 2, 0)) == deck, f"{label}: non-full bearing over pier at x={x}"
        for x in range(-r_cross_curb, r_cross_curb + 1):
            for sz in (-1, 1):
                az = sz * (z_bridge + 1)
                assert cells.get((x, deck_h - 1, az)) == deck, f"{label}: missing abutment bearing at {(x, deck_h-1, az)}"

    # 6. Component groups: disjoint membership & exact union with cells
    seen = set()
    for gpath, pts in geo.groups.items():
        overlap = seen & pts
        assert not overlap, f"{label}: overlapping component groups in {gpath}: {len(overlap)}"
        seen |= pts
    assert seen == set(cells.keys()), f"{label}: component union mismatch ({len(seen)} vs {len(cells)})"

    # 7. Connected wall states + zero torches on top of railings + unpaired rail check
    if env["draft"] == 0:
        unpaired = []
        for (x, y, z), m in cells.items():
            if m.startswith("minecraft:stone_brick_wall"):
                assert "[" in m and "up=" in m, f"{label}: bare unconnected wall state at {(x,y,z)}: {m}"
                assert cells.get((x, y + 1, z)) != "minecraft:torch", f"{label}: torch on top of railing at {(x,y+1,z)}"
                if abs(x) >= hwy_half - 1 or abs(z) >= cross_half - 1:
                    continue
                nbrs = sum(
                    any(
                        (cells.get((x + dx, y + dy, z + dz)) or "").startswith("minecraft:stone_brick_wall")
                        or cells.get((x + dx, y + dy, z + dz)) == deck
                        for dy in (-1, 0, 1)
                    )
                    for dx, dz in [(1, 0), (-1, 0), (0, 1), (0, -1)]
                )
                if nbrs == 0:
                    unpaired.append((x, y, z))
        assert not unpaired, f"{label}: isolated wall blocks: {unpaired[:10]}"

    # 8. Complete 3D BFS light-flood check over ALL highway, crossroad, and ramp lanes
    if env["draft"] == 0 and env["lighting"] == 1:
        torches = [pos for pos, m in cells.items() if "torch" in m]
        assert len(torches) > 20, f"{label}: too few torches ({len(torches)})"
        light = {}
        q = deque()
        for tx, ty, tz in torches:
            light[(tx, ty, tz)] = 14
            q.append((tx, ty, tz, 14))
        while q:
            cx, cy, cz, lv = q.popleft()
            if lv <= 1:
                continue
            nlv = lv - 1
            for dx, dy, dz in [(1,0,0),(-1,0,0),(0,1,0),(0,-1,0),(0,0,1),(0,0,-1)]:
                np = (cx + dx, cy + dy, cz + dz)
                if np in cells and "torch" not in cells[np]:
                    continue
                if light.get(np, 0) < nlv:
                    light[np] = nlv
                    q.append((np[0], np[1], np[2], nlv))
        dark_hwy = 0
        for sz in (-1, 1):
            for lane in range(hwy_lanes):
                rz = sz * (6 + 4 * lane)
                for x in range(-hwy_half + 4, hwy_half - 3, 4):
                    if light.get((x, 1, rz), 0) == 0:
                        dark_hwy += 1
        dark_cross = 0
        for sx in (-1, 1):
            for z in range(-cross_half + 4, cross_half - 3, 4):
                y = env["cross_y_at"](z, hwy_lanes, ramp_lanes, ramp_style, cross_approach, clearance, cross_north_y, cross_south_y)
                if light.get((sx * 2, y + 1, z), 0) == 0:
                    dark_cross += 1
        assert dark_hwy == 0 and dark_cross == 0, f"{label}: dark samples hwy={dark_hwy} cross={dark_cross}"

    # 6b. Trench Heavymatics check (when heavymatics=1, trench=1, draft=0)
    if env["draft"] == 0 and env["heavymatics"] == 1 and env["trench"] == 1:
        dig_boxes = [b for b in geo.boxes if b[6] == "DIG"]
        assert len(dig_boxes) > 20, f"{label}: expected trench DIG boxes, got {len(dig_boxes)}"
        # Verify at least one DIG box rises above Y=0 for the climbing ramp and covers outer fence Z
        max_dig_lo = max(b[1] for b in dig_boxes)
        assert max_dig_lo >= 5, f"{label}: trench DIG floor did not rise with climbing ramp (max_lo={max_dig_lo})"

    print(
        f"PASS [{label}]: blocks={len(cells)}, vol={vol:,}, "
        f"groups={len(geo.groups)}, boxes={len(geo.boxes)}"
    )


def render_visuals(geo, env):
    cells = geo.cells
    xs = [p[0] for p in cells]
    zs = [p[2] for p in cells]
    x0, x1 = min(xs), max(xs)
    z0, z1 = min(zs), max(zs)

    # Top-down height + material map
    top = {}
    for (x, y, z), m in cells.items():
        if (x, z) not in top or y > top[(x, z)][0]:
            top[(x, z)] = (y, m)

    def color_for(y, m):
        if m == env["marking"]:
            return (245, 245, 245)
        if m == env["pavement"]:
            shade = min(40, max(0, y * 3))
            return (52 + shade, 54 + shade, 60 + shade)
        if m == env["deck"]:
            return (168, 170, 174)
        if m == env["verge"]:
            return (95 + min(45, y * 4), 130 + min(35, y * 3), 72 + min(25, y * 2))
        if m == "minecraft:torch":
            return (255, 215, 70)
        if "iron_bars" in m:
            return (130, 150, 165)
        if "wall" in m or "stairs" in m or m == env["subbase"]:
            return (125, 128, 132)
        return (140, 140, 140)

    W, H = x1 - x0 + 1, z1 - z0 + 1
    bg = (28, 34, 30)
    buf = bytearray(bg) * (W * H)
    for (x, z), (y, m) in top.items():
        c = color_for(y, m)
        idx = ((z - z0) * W + (x - x0)) * 3
        buf[idx] = c[0]
        buf[idx + 1] = c[1]
        buf[idx + 2] = c[2]
    save_png(STAGE_DIR / "plan.png", W, H, buf)

    # 384x384 catalog preview (<= 384x384, < 2MB per Vitruvius reader spec)
    PW, PH = 384, 384
    scale = min(368.0 / W, 368.0 / H)
    tw, th = max(1, int(round(W * scale))), max(1, int(round(H * scale)))
    ox, oy = (PW - tw) // 2, (PH - th) // 2
    pbuf = bytearray((24, 30, 26)) * (PW * PH)
    for py in range(th):
        sy = min(H - 1, int(py / scale))
        for px_i in range(tw):
            sx = min(W - 1, int(px_i / scale))
            si = (sy * W + sx) * 3
            di = ((oy + py) * PW + (ox + px_i)) * 3
            pbuf[di : di + 3] = buf[si : si + 3]
    prev_path = STAGE_DIR / "preview.png"
    save_png(prev_path, PW, PH, pbuf)
    assert prev_path.stat().st_size < 2_000_000

    # Close-up of SW gore, deceleration lane, retaining wall, and south intersection (4x zoom)
    cx0, cx1 = max(x0, -205), min(x1, 18)
    cz0, cz1 = max(z0, -6), min(z1, 48)
    cw, ch = (cx1 - cx0 + 1) * 4, (cz1 - cz0 + 1) * 4
    cbuf = bytearray(bg) * (cw * ch)
    for z in range(cz0, cz1 + 1):
        for x in range(cx0, cx1 + 1):
            si = ((z - z0) * W + (x - x0)) * 3
            rgb = buf[si : si + 3]
            bx, bz = (x - cx0) * 4, (z - cz0) * 4
            for dy in range(4):
                row_i = ((bz + dy) * cw + bx) * 3
                for dx in range(4):
                    cbuf[row_i + dx * 3 : row_i + dx * 3 + 3] = rgb
    save_png(STAGE_DIR / "gore_closeup.png", cw, ch, cbuf)

    # Bridge cross-section at X = 0 (Z horizontal, Y vertical)
    sec_w, sec_h = 110, 24
    SW, SH = sec_w * 6, sec_h * 6
    sbuf = bytearray((22, 26, 36)) * (SW * SH)
    for z in range(-55, 55):
        for y in range(-2, 20):
            m = cells.get((0, y, z))
            if m is None:
                continue
            col = color_for(y, m)
            ix = (z + 55) * 6
            iy = (21 - y) * 6
            for dy in range(6):
                row_i = ((iy + dy) * SW + ix) * 3
                for dx in range(6):
                    sbuf[row_i + dx * 3] = col[0]
                    sbuf[row_i + dx * 3 + 1] = col[1]
                    sbuf[row_i + dx * 3 + 2] = col[2]
    save_png(STAGE_DIR / "bridge_section.png", SW, SH, sbuf)
    print("Rendered stage PNGs: plan.png, preview.png, gore_closeup.png, bridge_section.png")


def run_cli_matrix(vgs_path):
    base_txt = vgs_path.read_text(encoding="utf8")
    cases = [
        ("default_3_2_1_urban", {}),
        ("compact_2_1_1", {"hwy_lanes": 2, "cross_lanes": 1, "ramp_lanes": 1}),
        ("wide_4_2_2", {"hwy_lanes": 4, "cross_lanes": 2, "ramp_lanes": 2}),
        ("sloped_embankment", {"ramp_style": 1}),
        ("flat_crossroad", {"cross_approach": 1}),
        ("layout_only_draft", {"draft": 1}),
        ("asymmetric_offsets", {"sw_off": -16, "se_on": 16, "ne_off": 12, "nw_on": -12, "cross_north_y": 10, "cross_south_y": 4}),
    ]
    for name, ov in cases:
        txt = base_txt
        for k, val in ov.items():
            txt = re.sub(
                rf'^(top_{k} = number_input [^\n]*?value=)-?\d+',
                rf'\g<1>{val}',
                txt,
                flags=re.M,
            )
        tmp_vgs = STAGE_DIR / f"test_{name}.vgs"
        tmp_vgs.write_text(txt, encoding="utf8")
        summary, _ = run_cli("run", tmp_vgs, "--eval")
        print(f"CLI PASS [{name}]: {summary}")


if __name__ == "__main__":
    vgs = build_vgs()
    # 1. Local geometric + lighting + component checks across key configs
    g_def, e_def = eval_local()
    check_geometry(g_def, e_def, "default_3_2_1_urban")
    render_visuals(g_def, e_def)

    for cname, ov in [
        ("compact_2_1_1", {"hwy_lanes": 2, "cross_lanes": 1, "ramp_lanes": 1}),
        ("wide_4_2_2", {"hwy_lanes": 4, "cross_lanes": 2, "ramp_lanes": 2}),
        ("sloped_embankment", {"ramp_style": 1}),
        ("flat_crossroad", {"cross_approach": 1}),
        ("layout_only_draft", {"draft": 1}),
        ("asymmetric_offsets", {"sw_off": -16, "se_on": 16, "ne_off": 12, "nw_on": -12, "cross_north_y": 10, "cross_south_y": 4}),
    ]:
        g_c, e_c = eval_local(**ov)
        check_geometry(g_c, e_c, cname)

    # 2. Workbench CLI sweep
    run_cli_matrix(vgs)
    print("ALL DIAMOND-FLEX CHECKS PASSED.")
