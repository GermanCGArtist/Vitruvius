package dev.vitruvius.editor.workbench;

import java.util.*;

/**
 * Context-aware autocomplete, inline signature calltips, and Houdini-SOP-style snippets
 * for Vitruvius's Python node editor. Pure Java (no Minecraft or ImGui imports).
 */
public final class PythonCompletion {
    private PythonCompletion() {}

    public enum Kind { METHOD, FUNCTION, GLOBAL, MODULE, KEYWORD, LOCAL, BLOCK }

    public record Item(String label, String insertText, String signature, String doc, Kind kind) {}

    public record Context(int replaceStart, int replaceEnd, String prefix, List<Item> items, boolean autoTrigger) {}

    public record Calltip(String name, String signature, String doc, int activeArg) {}

    public record Snippet(String name, String description, String code) {}

    public static final List<Item> GEO_WRITABLE = List.of(
            method("role_column","role_column(x,y0,y1,z,role,name)","Inclusive earthworks column."),
            method("compact_roles","compact_roles()","Merge adjacent matching boxes."),
            method("set", "set(x, y, z, block)", "Place a block at integer coordinates (x, y, z)."),
            method("get", "get(x, y, z) -> str | None", "Return the block state string at (x, y, z), or None if empty."),
            method("has", "has(x, y, z) -> bool", "Return True if a block exists at (x, y, z)."),
            method("remove", "remove(x, y, z)", "Remove any block at (x, y, z)."),
            method("fill", "fill(x1, y1, z1, x2, y2, z2, block)", "Fill the inclusive box between two corners with block (or None to clear)."),
            method("clear", "clear()", "Remove all blocks, groups, and winners from this geometry."),
            method("count", "count() -> int", "Return the number of blocks in this geometry."),
            method("blocks", "blocks() -> list[(x, y, z, block)]", "Return a list of (x, y, z, block) tuples."),
            method("positions", "positions() -> list[(x, y, z)]", "Return a list of (x, y, z) block coordinates."),
            method("bounds", "bounds() -> (minx, miny, minz, maxx, maxy, maxz) | None", "Inclusive min/max bounding box, or None when empty."),
            method("copy", "copy() -> Geometry", "Return a writable deep copy of this geometry."),
            method("merge", "merge(other_geo, dx=0, dy=0, dz=0)", "Merge another geometry into this one with an optional offset."),
            method("group", "group(name) -> list[(x, y, z)]", "Return coordinates of blocks in the named group."),
            method("groups", "groups() -> list[str]", "Return the list of group names on this geometry."),
            method("add_to_group", "add_to_group(name, x, y, z)", "Add coordinate (x, y, z) to a named group.")
    );

    public static final List<Item> GEO_READONLY = List.of(
            method("get", "get(x, y, z) -> str | None", "Return the block state string at (x, y, z), or None if empty."),
            method("has", "has(x, y, z) -> bool", "Return True if a block exists at (x, y, z)."),
            method("count", "count() -> int", "Return the number of blocks in this geometry."),
            method("blocks", "blocks() -> list[(x, y, z, block)]", "Return a list of (x, y, z, block) tuples."),
            method("positions", "positions() -> list[(x, y, z)]", "Return a list of (x, y, z) block coordinates."),
            method("bounds", "bounds() -> (minx, miny, minz, maxx, maxy, maxz) | None", "Inclusive min/max bounding box, or None when empty."),
            method("copy", "copy() -> Geometry", "Return a writable deep copy of this geometry."),
            method("group", "group(name) -> list[(x, y, z)]", "Return coordinates of blocks in the named group."),
            method("groups", "groups() -> list[str]", "Return the list of group names on this geometry.")
    );

    public static final List<Item> MATH_MEMBERS = List.of(
            global("pi", "float", "Circle constant pi (~3.14159)."),
            global("e", "float", "Euler's number (~2.71828)."),
            global("tau", "float", "2 * pi (~6.28318)."),
            global("inf", "float", "Positive infinity."),
            method("sin", "sin(x) -> float", "Sine of x (radians)."),
            method("cos", "cos(x) -> float", "Cosine of x (radians)."),
            method("tan", "tan(x) -> float", "Tangent of x (radians)."),
            method("asin", "asin(x) -> float", "Arc sine of x (radians)."),
            method("acos", "acos(x) -> float", "Arc cosine of x (radians)."),
            method("atan", "atan(x) -> float", "Arc tangent of x (radians)."),
            method("atan2", "atan2(y, x) -> float", "Two-argument arc tangent (radians)."),
            method("sqrt", "sqrt(x) -> float", "Square root of x."),
            method("hypot", "hypot(*coords) -> float", "Euclidean distance / norm."),
            method("dist", "dist(p, q) -> float", "Euclidean distance between two sequences."),
            method("pow", "pow(x, y) -> float", "x raised to power y."),
            method("exp", "exp(x) -> float", "e raised to power x."),
            method("log", "log(x, base=e) -> float", "Logarithm of x."),
            method("log2", "log2(x) -> float", "Base-2 logarithm of x."),
            method("log10", "log10(x) -> float", "Base-10 logarithm of x."),
            method("floor", "floor(x) -> int", "Largest integer <= x."),
            method("ceil", "ceil(x) -> int", "Smallest integer >= x."),
            method("trunc", "trunc(x) -> int", "Truncate x toward zero."),
            method("fabs", "fabs(x) -> float", "Absolute value as float."),
            method("degrees", "degrees(rad) -> float", "Convert radians to degrees."),
            method("radians", "radians(deg) -> float", "Convert degrees to radians."),
            method("lerp", "lerp(a, b, t) -> float", "Linear interpolation a + (b - a) * t."),
            method("clamp", "clamp(x, lo, hi) -> float", "Clamp x to [lo, hi]."),
            method("isclose", "isclose(a, b) -> bool", "Return True if a and b are close.")
    );

    public static final List<Item> RANDOM_MEMBERS = List.of(
            method("random", "random() -> float", "Random float in [0.0, 1.0)."),
            method("uniform", "uniform(a, b) -> float", "Random float in [a, b]."),
            method("randint", "randint(a, b) -> int", "Random integer N such that a <= N <= b."),
            method("randrange", "randrange(start, stop=..., step=1) -> int", "Randomly selected element from range(start, stop, step)."),
            method("choice", "choice(seq)", "Choose a random element from a non-empty sequence."),
            method("shuffle", "shuffle(list)", "Shuffle list in place."),
            method("gauss", "gauss(mu, sigma) -> float", "Gaussian distribution sample."),
            method("seed", "seed(n=0)", "Reseed the random number generator.")
    );

    public static final List<Item> GLOBALS_AND_BUILTINS = List.of(
            global("terrain","Terrain","Saved terrain columns."),
            global("alignment","Alignment","Orthogonal route."),
            global("geo", "Geometry", "Output geometry (starts as a writable copy of Input 1)."),
            global("geo1", "Geometry (read-only)", "Input 1 geometry (read-only)."),
            global("geo2", "Geometry (read-only)", "Input 2 geometry (read-only)."),
            global("a", "number", "Number socket A."),
            global("b", "number", "Number socket B."),
            global("c", "number", "Number socket C."),
            global("seed", "int", "Node seed integer."),
            global("task_index", "int", "Zero-based task number, or 0 in a normal script."),
            global("task_count", "int", "Number of tasks in the # @parallel directive, otherwise 1."),
            global("task_seed", "int", "Seed of this task's independent random stream."),
            func("new_geo", "new_geo() -> Geometry", "Create a new empty writable Geometry object."),
            func("noise", "noise(x, y, z, scale=16, seed=0, octaves=1) -> float", "3D Perlin noise in [0..1]."),
            func("hash", "hash(x, y, z=0, w=0) -> float", "Deterministic spatial hash in [0..1]."),
            module("math", "module", "Built-in math module (sin, cos, sqrt, floor, pi, ...)."),
            module("random", "module", "Built-in seeded random module (random, randint, choice, ...)."),
            func("range", "range(stop) | range(start, stop, step=1)", "Generate a sequence of integers."),
            func("len", "len(obj) -> int", "Return the length of a sequence, dict, or geometry."),
            func("int", "int(x) -> int", "Convert number or string to integer."),
            func("float", "float(x) -> float", "Convert number or string to float."),
            func("str", "str(x) -> str", "Convert value to string."),
            func("bool", "bool(x) -> bool", "Convert value to True or False."),
            func("list", "list(iterable=()) -> list", "Build a list."),
            func("tuple", "tuple(iterable=()) -> tuple", "Build an immutable tuple."),
            func("dict", "dict(...) -> dict", "Build a dictionary."),
            func("set", "set(iterable=()) -> set", "Build a set."),
            func("min", "min(arg1, arg2, ...) -> value", "Smallest item or smallest argument."),
            func("max", "max(arg1, arg2, ...) -> value", "Largest item or largest argument."),
            func("abs", "abs(x) -> number", "Absolute value."),
            func("sum", "sum(iterable, start=0) -> number", "Sum of items."),
            func("round", "round(number, ndigits=0)", "Round a number."),
            func("sorted", "sorted(iterable, key=None, reverse=False) -> list", "Return a new sorted list."),
            func("reversed", "reversed(seq) -> list", "Return a reversed sequence."),
            func("enumerate", "enumerate(iterable, start=0) -> list[(i, x)]", "Yield (index, value) pairs."),
            func("zip", "zip(*iterables) -> list[tuple]", "Aggregate elements from each iterable."),
            func("any", "any(iterable) -> bool", "True if any element is truthy."),
            func("all", "all(iterable) -> bool", "True if all elements are truthy."),
            func("print", "print(*values, sep=' ')", "Print output below the Python node editor."),
            func("isinstance", "isinstance(obj, type) -> bool", "Check value type."),
            func("type", "type(obj) -> str", "Return the type name of obj.")
    );

    public static final List<Snippet> SNIPPETS = List.of(
            new Snippet("Terrain Wave", "Sin/cos undulating platform using math", PythonNode.DEFAULT_CODE),
            new Snippet("Hollow Box / Room", "Shell using geo.fill() with inner air cut", """
                    # Build a hollow room of size (a, b, c) with defaults
                    w = int(a) if a > 0 else 11
                    h = int(b) if b > 0 else 6
                    d = int(c) if c > 0 else 11
                    geo.clear()
                    geo.fill(0, 0, 0, w - 1, h - 1, d - 1, "minecraft:stone_bricks")
                    geo.fill(1, 1, 1, w - 2, h - 2, d - 2, None)
                    """),
            new Snippet("Spiral Staircase", "Rotating stair steps around a central pillar", """
                    import math
                    geo.clear()
                    steps = int(a) if a > 0 else 16
                    radius = max(2, int(b) if b > 0 else 4)
                    geo.fill(0, 0, 0, 0, steps, 0, "minecraft:stone_bricks")
                    for i in range(steps):
                        ang = i * 0.45
                        x = round(math.cos(ang) * radius)
                        z = round(math.sin(ang) * radius)
                        geo.set(x, i, z, "minecraft:oak_planks")
                    """),
            new Snippet("Noise Hills", "3D Perlin noise heightmap terrain", """
                    size_x = int(a) if a > 0 else 24
                    size_z = int(b) if b > 0 else 24
                    scale = c if c > 0 else 14.0
                    geo.clear()
                    for x in range(size_x):
                        for z in range(size_z):
                            h = int(2 + 10 * noise(x, 0, z, scale=scale, seed=seed, octaves=3))
                            for y in range(h):
                                block = "minecraft:grass_block" if y == h - 1 else ("minecraft:dirt" if y >= h - 3 else "minecraft:stone")
                                geo.set(x, y, z, block)
                    """),
            new Snippet("Weather Input Blocks", "Replace a random share of Input 1 blocks", """
                    import random
                    chance = a if 0 < a <= 1 else 0.25
                    for x, y, z, block in geo1.blocks():
                        if block == "minecraft:stone_bricks" and random.random() < chance:
                            geo.set(x, y, z, "minecraft:mossy_stone_bricks")
                    """),
            new Snippet("Top Surface Detail", "Scatter blocks on exposed upward faces of geo1", """
                    import random
                    chance = a if 0 < a <= 1 else 0.15
                    for x, y, z, block in geo1.blocks():
                        if not geo1.has(x, y + 1, z) and random.random() < chance:
                            geo.set(x, y + 1, z, "minecraft:lantern")
                    """),
            new Snippet("Combine Inputs (A - B)", "Subtract geo2 from geo1 (boolean difference)", """
                    geo.clear()
                    for x, y, z, block in geo1.blocks():
                        if not geo2.has(x, y, z):
                            geo.set(x, y, z, block)
                    """),
            new Snippet("Bounds & Print Inspect", "Print bounds and block breakdown of Input 1", """
                    b = geo1.bounds()
                    print("count:", geo1.count(), "bounds:", b)
                    counts = {}
                    for _, _, _, blk in geo1.blocks():
                        counts[blk] = counts.get(blk, 0) + 1
                    for blk, n in sorted(counts.items()):
                        print(f"  {blk}: {n}")
                    """),
            new Snippet("Tree & Shrub Generator", "Parametric trees & shrubs with dropdowns, non-wood stone bark blends, details & seed", """
                    # Tree & Shrub Generator for Vitruvius Python Node
                    # @param form choice "Form" Tree Shrub
                    # @param species choice "Species" Oak Pine Willow Ancient "Pale Oak" Birch
                    # @param height int "Height" 20 3 48
                    # @param spread float "Spread" 1.0 0.5 2.2
                    # @param details bool "Details" true
                    # @param bark_override block "Bark Override" ""
                    # @param leaf_override block "Leaves Override" ""
                    # Groups: "roots", "trunk", "branches", "leaves", "details"
                    from math import cos, sin, floor, ceil, dist, lerp, clamp, hypot, pi, tau
                    from random import uniform, randint

                    PAL = {
                      0: ("Oak", ("dark_oak_wood", "oak_wood", "oak_wood", "stripped_oak_wood"), ("muddy_mangrove_roots", "oak_wood"),
                          "oak_slab", "oak_stairs", "oak_fence", "oak_trapdoor", ("oak", "oak", "oak", "azalea"), "oak"),
                      1: ("Pine", ("dark_oak_wood", "spruce_wood", "spruce_wood", "stripped_spruce_wood"), ("spruce_wood", "coarse_dirt"),
                          "spruce_slab", "spruce_stairs", "spruce_fence", "spruce_trapdoor", ("spruce", "spruce", "spruce", "dark_oak"), "pine"),
                      2: ("Willow", ("dark_oak_wood", "dark_oak_wood", "spruce_wood", "oak_wood"), ("muddy_mangrove_roots", "mangrove_roots"),
                          "dark_oak_slab", "dark_oak_stairs", "dark_oak_fence", "dark_oak_trapdoor", ("oak", "mangrove", "azalea"), "willow"),
                      3: ("Ancient", ("dark_oak_wood", "dark_oak_wood", "spruce_wood", "stripped_dark_oak_wood"), ("muddy_mangrove_roots", "mossy_cobblestone"),
                          "dark_oak_slab", "dark_oak_stairs", "dark_oak_fence", "dark_oak_trapdoor", ("dark_oak", "oak", "azalea", "flowering_azalea"), "ancient"),
                      4: ("Pale Oak", ("basalt", "tuff", "pale_oak_wood", "andesite", "cobblestone"), ("tuff", "pale_moss_block"),
                          "andesite_slab", "tuff_stairs", "pale_oak_fence", "pale_oak_trapdoor", ("pale_oak", "pale_oak", "pale_oak"), "pale"),
                      5: ("Birch", ("birch_wood", "birch_wood", "diorite", "calcite", "stripped_birch_wood"), ("coarse_dirt", "diorite"),
                          "birch_slab", "birch_stairs", "birch_fence", "birch_trapdoor", ("birch", "birch", "birch", "azalea"), "birch"),
                    }

                    FORM = int(form) % 2
                    ST = int(species) % len(PAL)
                    H = int(clamp(height, 3, 48))
                    SP = clamp(spread, 0.5, 2.2)
                    DET = bool(details)
                    BARK_OV = bark_override.strip()
                    LEAF_OV = leaf_override.strip()
                    P_NAME, P_BARK, P_SOIL, P_SLAB, P_STAIR, P_FENCE, P_TRAP, P_LV, P_MODE = PAL[ST]
                    CARPET = "pale_moss_carpet" if P_MODE == "pale" else "moss_carpet"

                    base_y = 0
                    if geo1.count() > 0:
                      bn = geo1.bounds()
                      if bn is not None:
                        ys = int(bn[4])
                        while ys >= int(bn[1]):
                          if geo1.has(0, ys, 0):
                            base_y = ys + 1
                            break
                          ys -= 1

                    wood_c, root_c, trunk_c, br_c, leaf_c, det_c = {}, {}, {}, {}, {}, {}
                    DIRS = ((1, 0), (-1, 0), (0, 1), (0, -1))

                    def ri(v): return int(floor(v + 0.5))

                    def facing(dx, dz):
                      return ("east" if dx >= 0 else "west") if abs(dx) >= abs(dz) else ("south" if dz >= 0 else "north")

                    def pick_bark(ix, iy, iz, grp, ax):
                      if BARK_OV:
                        return BARK_OV
                      n = noise(ix, iy * 0.32, iz, scale=4.5, seed=seed + 17, octaves=2)
                      if iy <= base_y + 2 and grp == "roots":
                        if n < 0.42 * (1.0 - (iy - base_y) / 3.0) + 0.14:
                          return P_SOIL[0] if hash(ix, iy, iz, seed + 23) < 0.65 else P_SOIL[1]
                      v = clamp(n + (iy - base_y) / max(12.0, H) * 0.14 - 0.08, 0.0, 0.999)
                      blk = P_BARK[int(v * len(P_BARK))]
                      if blk.endswith("_wood") or blk == "basalt":
                        return f"{blk}[axis={ax}]"
                      return blk

                    def put_wood(x, y, z, grp, ax="y"):
                      ix, iy, iz = ri(x), ri(y), ri(z)
                      p = (ix, iy, iz)
                      if p in wood_c: return
                      geo.set(ix, iy, iz, pick_bark(ix, iy, iz, grp, ax))
                      geo.add_to_group(grp, ix, iy, iz)
                      wood_c[p] = grp
                      if grp == "roots": root_c[p] = True
                      elif grp == "trunk": trunk_c[p] = True
                      elif grp == "branches": br_c[p] = True
                      if p in leaf_c: del leaf_c[p]
                      if p in det_c: del det_c[p]

                    def put_leaf(x, y, z, ov=None):
                      ix, iy, iz = ri(x), ri(y), ri(z)
                      p = (ix, iy, iz)
                      if p in wood_c or p in leaf_c or p in det_c: return
                      if LEAF_OV:
                        blk = LEAF_OV
                      elif ov is not None:
                        blk = f"{ov}_leaves[persistent=true]"
                      else:
                        lv = P_LV[min(len(P_LV) - 1, int(hash(ix, iy, iz, seed + 91) * len(P_LV)))]
                        blk = f"{lv}_leaves[persistent=true]"
                      geo.set(ix, iy, iz, blk)
                      geo.add_to_group("leaves", ix, iy, iz)
                      leaf_c[p] = True

                    def put_det(ix, iy, iz, blk, rep_leaf=False):
                      p = (ix, iy, iz)
                      if p in wood_c or p in det_c: return False
                      if p in leaf_c:
                        if not rep_leaf: return False
                        del leaf_c[p]
                      geo.set(ix, iy, iz, blk)
                      geo.add_to_group("details", ix, iy, iz)
                      det_c[p] = True
                      return True

                    def sphere_wood(cx, cy, cz, r, grp, ax="y"):
                      if r <= 0.6:
                        put_wood(cx, cy, cz, grp, ax)
                        return
                      rc, r2 = int(ceil(r)), r * r
                      for dx in range(-rc, rc + 1):
                        for dy in range(-rc, rc + 1):
                          for dz in range(-rc, rc + 1):
                            if dx * dx + dy * dy + dz * dz <= r2:
                              put_wood(cx + dx, cy + dy, cz + dz, grp, ax)

                    def curve_wood(p0, p1, p2, r0, r1, grp, twig=False):
                      st = max(4, int((dist(p0, p1) + dist(p1, p2)) * 1.6))
                      for i in range(st + 1):
                        t = i / st
                        u = 1.0 - t
                        x = u * u * p0[0] + 2.0 * u * t * p1[0] + t * t * p2[0]
                        y = u * u * p0[1] + 2.0 * u * t * p1[1] + t * t * p2[1]
                        z = u * u * p0[2] + 2.0 * u * t * p1[2] + t * t * p2[2]
                        tx = 2.0 * u * (p1[0] - p0[0]) + 2.0 * t * (p2[0] - p1[0])
                        ty = 2.0 * u * (p1[1] - p0[1]) + 2.0 * t * (p2[1] - p1[1])
                        tz = 2.0 * u * (p1[2] - p0[2]) + 2.0 * t * (p2[2] - p1[2])
                        ax = "y" if abs(ty) >= abs(tx) and abs(ty) >= abs(tz) else ("x" if abs(tx) >= abs(tz) else "z")
                        r = lerp(r0, r1, t)
                        if DET and twig and t > 0.84 and r < 0.5: put_det(ri(x), ri(y), ri(z), P_FENCE, True)
                        else: sphere_wood(x, y, z, r, grp, ax)

                    def leaf_blob(cx, cy, cz, rx, ry, rz, dens=0.8, min_y=None):
                      irx, iry, irz = int(ceil(rx + 1)), int(ceil(ry + 1)), int(ceil(rz + 1))
                      for dx in range(-irx, irx + 1):
                        nx = dx / max(0.5, rx)
                        for dy in range(-iry, iry + 1):
                          wy = cy + dy
                          if min_y is not None and wy < min_y: continue
                          ny = dy / max(0.5, ry)
                          for dz in range(-irz, irz + 1):
                            nz = dz / max(0.5, rz)
                            d2 = nx * nx + ny * ny + nz * nz
                            if d2 > 1.25: continue
                            wx, wz = cx + dx, cz + dz
                            if d2 <= 1.0 + (noise(wx, wy, wz, scale=5.0, seed=seed + 31, octaves=2) - 0.5) * 0.55:
                              if d2 < 0.45 or hash(wx, wy, wz, seed + 53) < dens: put_leaf(wx, wy, wz)

                    def hang_vines(ix, y0, iz, ln, face):
                      for i in range(ln):
                        wy = y0 - i
                        if wy < base_y or (ix, wy, iz) in wood_c or (ix, wy, iz) in leaf_c or (ix, wy, iz) in det_c: break
                        put_det(ix, wy, iz, f"vine[{face}=true]")

                    def hang_pale_moss(ix, y0, iz, ln):
                      for i in range(ln):
                        wy = y0 - i
                        if wy <= base_y or (ix, wy, iz) in wood_c or (ix, wy, iz) in leaf_c or (ix, wy, iz) in det_c: break
                        tip = "true" if i == ln - 1 else "false"
                        put_det(ix, wy, iz, f"pale_hanging_moss[tip={tip}]")

                    def hang_berries(ix, y0, iz, ln):
                      for i in range(ln):
                        wy = y0 - i
                        if wy <= base_y + 1 or (ix, wy, iz) in wood_c or (ix, wy, iz) in leaf_c or (ix, wy, iz) in det_c: break
                        b = "true" if hash(ix, wy, iz, seed + 211) < 0.35 else "false"
                        put_det(ix, wy, iz, f"cave_vines[berries={b}]" if i == ln - 1 else f"cave_vines_plant[berries={b}]")

                    def hang_drape(ix, y0, iz, ln):
                      for i in range(1, ln + 1):
                        wy = y0 - i
                        if wy < base_y + 1 or (i > ln * 0.65 and hash(ix, wy, iz, seed + 77) < 0.25): break
                        put_leaf(ix, wy, iz, "oak")

                    def build_roots(tr, cnt, rlen):
                      for i in range(cnt):
                        ang, ln, sh = tau * i / cnt + uniform(-0.35, 0.35), rlen * uniform(0.75, 1.3), uniform(1.6, max(2.4, H * 0.16))
                        p0 = (0.0, base_y + sh, 0.0)
                        p1 = (cos(ang) * ln * 0.55, base_y + sh * 0.45, sin(ang) * ln * 0.55)
                        p2 = (cos(ang) * ln, base_y - 1.0, sin(ang) * ln)
                        curve_wood(p0, p1, p2, max(0.9, tr * 0.62), 0.55, "roots")
                        if DET: put_det(ri(cos(ang) * (ln + 0.9)), base_y, ri(sin(ang) * (ln + 0.9)), f"{P_SLAB}[type=bottom]")

                    def build_trunk(th, br, tr, lean_s):
                      ang, lean, sp = uniform(0.0, tau), H * lean_s * uniform(0.4, 1.0), []
                      st = max(8, int(th * 1.5))
                      for i in range(st + 1):
                        t = i / st
                        y, sw = base_y + t * th, sin(t * pi * 0.85) * lean
                        nx = (noise(t * 6.0, 0.0, 0.0, scale=4.0, seed=seed + 3) - 0.5) * lean * 0.9 * t
                        nz = (noise(0.0, 0.0, t * 6.0, scale=4.0, seed=seed + 7) - 0.5) * lean * 0.9 * t
                        x, z = cos(ang) * sw + nx, sin(ang) * sw + nz
                        r = lerp(br, tr, t) + (1.0 - min(1.0, t * 4.5)) ** 2 * (br * 0.45)
                        sphere_wood(x, y, z, r, "trunk", "y")
                        sp.append((x, y, z, r))
                      return sp

                    def at_sp(sp, t): return sp[int(clamp(t * (len(sp) - 1), 0, len(sp) - 1))]

                    def crook(sx, sy, sz, ang):
                      if DET: put_det(ri(sx + cos(ang) * 1.4), ri(sy - 0.8), ri(sz + sin(ang) * 1.4), f"{P_STAIR}[facing={facing(-cos(ang), -sin(ang))},half=top]", True)

                    def detail_pass(mids):
                      if not DET: return
                      for rx, ry, rz in list(root_c.keys()):
                        if ry < base_y or ry > base_y + 4: continue
                        if (rx, ry + 1, rz) not in wood_c and (rx, ry + 1, rz) not in leaf_c:
                          h = hash(rx, ry, rz, seed + 307)
                          if h < 0.28: put_det(rx, ry + 1, rz, CARPET)
                          elif h < 0.42: put_det(rx, ry + 1, rz, f"{P_SLAB}[type=bottom]")
                        if ry == base_y:
                          for dx, dz in DIRS:
                            nx, nz = rx + dx, rz + dz
                            if (nx, ry, nz) not in wood_c and (nx, ry + 1, nz) not in wood_c:
                              h2 = hash(nx, ry, nz, seed + 313)
                              if h2 < 0.24: put_det(nx, ry, nz, f"{P_STAIR}[facing={facing(-dx, -dz)},half=bottom]")
                              elif h2 < 0.30 and P_MODE not in ("pine", "pale"):
                                put_det(nx, ry, nz, "red_mushroom" if hash(nx, ry + 1, nz, seed + 317) < 0.4 else "brown_mushroom")
                      for tx, ty, tz in list(trunk_c.keys()):
                        if ty < base_y + 1 or ty > base_y + int(H * 0.65): continue
                        for dx, dz in DIRS:
                          nx, nz = tx + dx, tz + dz
                          if (nx, ty, nz) in wood_c or (nx, ty, nz) in leaf_c or (nx, ty, nz) in det_c: continue
                          h = hash(nx, ty, nz, seed + 353)
                          if h < 0.055 and (nx, ty - 1, nz) in wood_c: put_det(nx, ty, nz, f"{P_STAIR}[facing={facing(-dx, -dz)},half=bottom]")
                          elif h < 0.095: put_det(nx, ty, nz, f"{P_TRAP}[facing={facing(dx, dz)},open=true]")
                          elif h < 0.135 and P_MODE not in ("pine", "birch"): hang_vines(nx, ty, nz, randint(2, 5), facing(-dx, -dz))
                      for bx, by, bz in list(br_c.keys()):
                        if (bx, by + 1, bz) not in wood_c and (bx, by + 1, bz) not in leaf_c:
                          if hash(bx, by, bz, seed + 401) < (0.34 if P_MODE in ("ancient", "pale") else 0.15): put_det(bx, by + 1, bz, CARPET)
                        if (bx, by - 1, bz) not in wood_c and (bx, by - 1, bz) not in det_c:
                          h = hash(bx, by, bz, seed + 409)
                          if h < 0.12: put_det(bx, by - 1, bz, f"{P_SLAB}[type=top]")
                          elif h < 0.19 and (bx, by - 2, bz) not in wood_c: put_det(bx, by - 1, bz, P_FENCE)
                      vc = 0.045 if P_MODE == "oak" else 0.0 if P_MODE in ("pine", "birch") else 0.14 if P_MODE == "willow" else 0.085
                      if vc > 0:
                        for lx, ly, lz in list(leaf_c.keys()):
                          if ly < base_y + 4 or (lx, ly - 1, lz) in leaf_c or (lx, ly - 1, lz) in wood_c: continue
                          h = hash(lx, ly, lz, seed + 503)
                          if P_MODE == "pale" and h < 0.14:
                            hang_pale_moss(lx, ly - 1, lz, randint(2, 5))
                            continue
                          if P_MODE == "ancient" and h < 0.025:
                            hang_berries(lx, ly - 1, lz, randint(2, 5))
                            continue
                          if h < vc and P_MODE != "pale":
                            for dx, dz in DIRS:
                              nx, nz = lx + dx, lz + dz
                              if (nx, ly, nz) not in leaf_c and (nx, ly, nz) not in wood_c:
                                hang_vines(nx, ly, nz, randint(3, 8) if P_MODE == "willow" else randint(2, 5), facing(-dx, -dz))
                                break
                      if P_MODE in ("ancient", "willow", "pale") and len(mids) > 0:
                        for i in range(min(3 if P_MODE == "ancient" else 2, len(mids))):
                          ix, iy, iz = ri(mids[i][0]), ri(mids[i][1]), ri(mids[i][2])
                          yc = iy - 1
                          while yc > base_y + 3 and ((ix, yc, iz) in wood_c or (ix, yc, iz) in leaf_c): yc -= 1
                          if yc > base_y + 3:
                            cl = randint(1, 2)
                            for k in range(cl): put_det(ix, yc - k, iz, "iron_chain[axis=y]")
                            put_det(ix, yc - cl, iz, "soul_lantern[hanging=true]" if P_MODE == "pale" else "lantern[hanging=true]")

                    def gen_broadleaf(lean_s, b_mult, r_mult):
                      br = max(1.0, H * r_mult)
                      build_roots(br, randint(4, 6), br * 2.3 * SP)
                      sp = build_trunk(H * 0.68, br, max(0.55, br * 0.42), lean_s)
                      nb, blobs, mids = max(5, int(H * b_mult)), [], []
                      for i in range(nb):
                        ta = lerp(0.44, 0.98, i / max(1, nb - 1))
                        sx, sy, sz, sr = at_sp(sp, ta)
                        ang, bl = i * 2.39996 + uniform(-0.3, 0.3), H * uniform(0.28, 0.46) * SP * lerp(1.15, 0.75, ta)
                        rise = bl * uniform(0.35, 0.72)
                        mid = (sx + cos(ang) * bl * 0.55, sy + rise * 0.65, sz + sin(ang) * bl * 0.55)
                        tip = (sx + cos(ang) * bl, sy + rise, sz + sin(ang) * bl)
                        r0 = max(0.55, sr * 0.72)
                        curve_wood((sx, sy, sz), mid, tip, r0, 0.40, "branches", True)
                        crook(sx, sy, sz, ang)
                        mids.append(mid)
                        blobs.append((tip[0], tip[1], tip[2], bl * 0.58))
                        for j in range(randint(2, 3)):
                          a2, tl = ang + (-1 if j % 2 == 0 else 1) * uniform(0.45, 0.95), bl * uniform(0.42, 0.65)
                          ts = mid if j == 0 else (lerp(sx, tip[0], 0.65), lerp(sy, tip[1], 0.65), lerp(sz, tip[2], 0.65))
                          tm = (ts[0] + cos(a2) * tl * 0.5, ts[1] + tl * 0.35, ts[2] + sin(a2) * tl * 0.5)
                          tt = (ts[0] + cos(a2) * tl, ts[1] + tl * uniform(0.25, 0.6), ts[2] + sin(a2) * tl)
                          curve_wood(ts, tm, tt, max(0.45, r0 * 0.6), 0.32, "branches", True)
                          blobs.append((tt[0], tt[1], tt[2], tl * 0.68))
                      top = sp[-1]
                      blobs.append((top[0], top[1] + 2.0, top[2], H * 0.24 * SP))
                      for cx, cy, cz, rad in blobs:
                        r = max(2.2, rad)
                        leaf_blob(cx, cy + 0.6, cz, r, r * 0.68, r, 0.80)
                      detail_pass(mids)

                    def gen_pine():
                      br = max(1.0, H * 0.06)
                      build_roots(br, randint(4, 5), br * 1.9 * SP)
                      sp = build_trunk(H * 0.92, br, 0.45, 0.04)
                      tiers, max_r = max(5, int(H * 0.45)), H * 0.30 * SP
                      for tier in range(tiers):
                        t = lerp(0.22, 0.96, tier / max(1, tiers - 1))
                        sx, sy, sz, sr = at_sp(sp, t)
                        tr, bg = max(1.5, max_r * ((1.0 - t) ** 0.85) * uniform(0.88, 1.12)), max(4, int(5 + (1.0 - t) * 4))
                        for k in range(bg):
                          ang, dr = tier * 0.9 + tau * k / bg + uniform(-0.22, 0.22), -tr * uniform(0.22, 0.42)
                          mid = (sx + cos(ang) * tr * 0.55, sy + dr * 0.35, sz + sin(ang) * tr * 0.55)
                          tip = (sx + cos(ang) * tr, sy + dr, sz + sin(ang) * tr)
                          if tr > 2.4: curve_wood((sx, sy, sz), mid, tip, max(0.5, sr * 0.6), 0.32, "branches", True)
                          leaf_blob(mid[0], mid[1] + 0.4, mid[2], tr * 0.42, 1.4, tr * 0.42, 0.85)
                          leaf_blob(tip[0], tip[1] + 0.2, tip[2], tr * 0.38, 1.3, tr * 0.38, 0.80)
                      top, sph = sp[-1], max(3, int(H * 0.16))
                      for dy in range(sph):
                        r = max(0.4, (1.0 - dy / sph) * 2.1)
                        leaf_blob(top[0], top[1] + dy, top[2], r, 1.0, r, 0.92)
                      if DET:
                        tx, ty, tz = ri(top[0]), ri(top[1] + sph), ri(top[2])
                        put_det(tx, ty, tz, P_FENCE, True)
                        put_det(tx, ty + 1, tz, P_FENCE, True)
                      detail_pass([])

                    def gen_willow():
                      br = max(1.3, H * 0.085)
                      build_roots(br, randint(5, 7), br * 2.6 * SP)
                      sp = build_trunk(H * 0.62, br, max(0.7, br * 0.48), 0.14)
                      nb, anc, mids = max(6, int(H * 0.35)), [], []
                      for i in range(nb):
                        ta = lerp(0.55, 0.98, i / max(1, nb - 1))
                        sx, sy, sz, sr = at_sp(sp, ta)
                        ang, bl = i * 2.39996 + uniform(-0.25, 0.25), H * uniform(0.38, 0.56) * SP
                        ah = bl * uniform(0.35, 0.55)
                        mid = (sx + cos(ang) * bl * 0.52, sy + ah, sz + sin(ang) * bl * 0.52)
                        tip = (sx + cos(ang) * bl, sy + ah * 0.25, sz + sin(ang) * bl)
                        curve_wood((sx, sy, sz), mid, tip, max(0.65, sr * 0.7), 0.38, "branches", True)
                        crook(sx, sy, sz, ang)
                        mids.append(mid)
                        leaf_blob(mid[0], mid[1] + 0.8, mid[2], bl * 0.42, bl * 0.28, bl * 0.42, 0.78)
                        leaf_blob(tip[0], tip[1] + 0.5, tip[2], bl * 0.36, bl * 0.26, bl * 0.36, 0.74)
                        anc.append((tip[0], tip[1], tip[2], bl * 0.36))
                        anc.append((mid[0], mid[1], mid[2], bl * 0.32))
                      for ax, ay, az, rad in anc:
                        r = int(ceil(rad))
                        for dx in range(-r, r + 1):
                          for dz in range(-r, r + 1):
                            d = hypot(dx, dz)
                            if d < rad * 0.45 or d > rad * 1.05: continue
                            wx, wz = ri(ax + dx), ri(az + dz)
                            if hash(wx, 0, wz, seed + 131) < 0.28:
                              vl = int(H * uniform(0.24, 0.52) * noise(wx, ay, wz, scale=7.0, seed=seed + 19))
                              if vl >= 2: hang_drape(wx, int(floor(ay)), wz, vl)
                      detail_pass(mids)

                    def gen_ancient():
                      br = max(1.6, H * 0.11)
                      build_roots(br, randint(6, 8), br * 3.0 * SP)
                      sp = build_trunk(H * 0.64, br, max(0.8, br * 0.45), 0.22)
                      nb, pads, mids = max(5, int(H * 0.28)), [], []
                      for i in range(nb):
                        ta = lerp(0.42, 0.96, i / max(1, nb - 1))
                        sx, sy, sz, sr = at_sp(sp, ta)
                        ang, bl = i * 2.39996 + uniform(-0.35, 0.35), H * uniform(0.40, 0.62) * SP
                        rise, tw = bl * uniform(0.18, 0.48), ang + uniform(-0.55, 0.55)
                        mid = (sx + cos(tw) * bl * 0.55, sy + rise * uniform(0.2, 0.8), sz + sin(tw) * bl * 0.55)
                        tip = (sx + cos(ang) * bl, sy + rise, sz + sin(ang) * bl)
                        r0 = max(0.75, sr * 0.78)
                        curve_wood((sx, sy, sz), mid, tip, r0, 0.45, "branches", True)
                        crook(sx, sy, sz, ang)
                        mids.append(mid)
                        pads.append((tip[0], tip[1] + 0.8, tip[2], bl * 0.48))
                        for side in (-1, 1):
                          fa, fl = ang + side * uniform(0.5, 1.0), bl * uniform(0.38, 0.58)
                          fm = (mid[0] + cos(fa) * fl * 0.5, mid[1] + fl * 0.25, mid[2] + sin(fa) * fl * 0.5)
                          ft = (mid[0] + cos(fa) * fl, mid[1] + fl * uniform(0.22, 0.52), mid[2] + sin(fa) * fl)
                          curve_wood(mid, fm, ft, max(0.5, r0 * 0.62), 0.34, "branches", True)
                          pads.append((ft[0], ft[1] + 0.6, ft[2], fl * 0.58))
                      for cx, cy, cz, rad in pads:
                        r = max(2.6, rad)
                        leaf_blob(cx, cy, cz, r, r * 0.46, r, 0.82)
                      detail_pass(mids)

                    def gen_shrub():
                      sh = H if H <= 8 else int(clamp(round(H * 0.22), 2, 7))
                      rad = max(2.0, sh * 0.85 * SP)
                      put_wood(0, base_y, 0, "roots", "y")
                      stems = randint(3, 5)
                      for i in range(stems):
                        ang = tau * i / stems + uniform(-0.4, 0.4)
                        sl = rad * uniform(0.55, 0.95)
                        sh_i = max(1.5, sh * uniform(0.55, 0.95))
                        p0 = (0.0, base_y, 0.0)
                        p1 = (cos(ang) * sl * 0.5, base_y + sh_i * 0.65, sin(ang) * sl * 0.5)
                        p2 = (cos(ang) * sl, base_y + sh_i * 0.85, sin(ang) * sl)
                        curve_wood(p0, p1, p2, 0.55, 0.32, "branches", True)
                        lr = max(1.6, rad * uniform(0.55, 0.82))
                        leaf_blob(p2[0] * 0.75, base_y + sh_i * 0.55, p2[2] * 0.75, lr, max(1.3, sh_i * 0.65), lr, 0.82, base_y)
                      leaf_blob(0, base_y + sh * 0.5, 0, rad * 0.85, max(1.5, sh * 0.7), rad * 0.85, 0.86, base_y)
                      if DET:
                        for lx, ly, lz in list(leaf_c.keys()):
                          h = hash(lx, ly, lz, seed + 613)
                          if (lx, ly + 1, lz) not in leaf_c and (lx, ly + 1, lz) not in wood_c and h < 0.14:
                            put_det(lx, ly + 1, lz, CARPET)
                          elif ly == base_y and h < 0.18:
                            for dx, dz in DIRS:
                              nx, nz = lx + dx, lz + dz
                              if (nx, base_y, nz) not in leaf_c and (nx, base_y, nz) not in wood_c:
                                if P_MODE == "pale": put_det(nx, base_y, nz, f"{P_SLAB}[type=bottom]")
                                elif P_MODE == "ancient" and h < 0.08: put_det(nx, base_y, nz, "red_mushroom" if hash(nx, 1, nz, seed) < 0.5 else "brown_mushroom")
                                elif P_MODE != "pine": put_det(nx, base_y, nz, CARPET)
                                break
                          elif P_MODE == "pale" and ly >= base_y + 2 and (lx, ly - 1, lz) not in leaf_c and h < 0.15:
                            hang_pale_moss(lx, ly - 1, lz, randint(1, 2))
                          elif P_MODE == "willow" and ly >= base_y + 2 and (lx, ly - 1, lz) not in leaf_c and h < 0.16:
                            for dx, dz in DIRS:
                              nx, nz = lx + dx, lz + dz
                              if (nx, ly, nz) not in leaf_c and (nx, ly, nz) not in wood_c:
                                hang_vines(nx, ly, nz, randint(1, 3), facing(-dx, -dz))
                                break

                    if FORM == 1: gen_shrub()
                    elif ST == 0: gen_broadleaf(0.10, 0.32, 0.075)
                    elif ST == 1: gen_pine()
                    elif ST == 2: gen_willow()
                    elif ST == 3: gen_ancient()
                    elif ST == 4: gen_ancient()
                    else: gen_broadleaf(0.06, 0.28, 0.055)

                    label = "shrub" if FORM == 1 else "tree"
                    print(f"{P_NAME} {label} | h={H}, spread={SP:.2f}, seed={seed}")
                    print(f"Blocks: {geo.count()} (wood={len(wood_c)}, leaves={len(leaf_c)}, details={len(det_c)})")
                    """)
    );

    public static Context complete(String text, int cursorPos, boolean explicit, List<String> blockIds) {
        if (text == null) text = "";
        int pos = Math.clamp(cursorPos, 0, text.length());

        // 1. Inside a string literal -> Minecraft block ID completion
        StringQuote quote = activeStringQuote(text, pos);
        if (quote != null) {
            String raw = quote.content();
            boolean looksLikeBlock = raw.startsWith("minecraft:")
                    || raw.contains(":")
                    || (explicit && !raw.isEmpty())
                    || followsBlockArg(text, quote.quoteStart());
            if (!looksLikeBlock || blockIds == null || blockIds.isEmpty()) {
                return new Context(pos, pos, "", List.of(), false);
            }
            List<Item> matches = matchBlocks(raw, blockIds);
            return new Context(quote.contentStart(), pos, raw, matches, !matches.isEmpty());
        }

        // 2. Check for identifier prefix ending at pos
        int wordStart = pos;
        while (wordStart > 0 && isIdentChar(text.charAt(wordStart - 1))) wordStart--;
        String prefix = text.substring(wordStart, pos);

        // 3. Attribute completion after '.'
        if (wordStart > 0 && text.charAt(wordStart - 1) == '.') {
            int objEnd = wordStart - 1;
            int objStart = objEnd;
            while (objStart > 0 && isIdentChar(text.charAt(objStart - 1))) objStart--;
            String objName = text.substring(objStart, objEnd);
            List<Item> candidates = memberCandidates(objName, text);
            List<Item> filtered = filterAndRank(candidates, prefix);
            return new Context(wordStart, pos, prefix, filtered, !filtered.isEmpty());
        }

        // 4. General identifier / keyword / local symbol completion
        if (!explicit && prefix.isEmpty()) return new Context(pos, pos, "", List.of(), false);
        List<Item> pool = new ArrayList<>(GLOBALS_AND_BUILTINS);
        pool.addAll(extractLocalSymbols(text, pos));
        for (String kw : PythonSyntax.KEYWORDS) {
            pool.add(new Item(kw, kw, "keyword", "", Kind.KEYWORD));
        }
        // Deduplicate by label (first wins: globals/locals override keywords if any)
        Map<String, Item> unique = new LinkedHashMap<>();
        for (Item item : pool) unique.putIfAbsent(item.label(), item);
        List<Item> filtered = filterAndRank(new ArrayList<>(unique.values()), prefix);
        return new Context(wordStart, pos, prefix, filtered, !filtered.isEmpty());
    }

    /** Computes an inline signature calltip for the innermost open '(' enclosing {@code cursorPos}, or null. */
    public static Calltip calltip(String text, int cursorPos) {
        if (text == null || cursorPos <= 0) return null;
        int pos = Math.clamp(cursorPos, 0, text.length());
        int lineStart = text.lastIndexOf('\n', pos - 1) + 1;
        // Scan within a reasonable window backward
        int scanFrom = Math.max(0, lineStart - 512);
        int depth = 0;
        int commas = 0;
        boolean inSingle = false, inDouble = false;
        // Walk forward from scanFrom to pos to know quote state accurately, tracking paren stack
        record Paren(int index, int commas) {}
        Deque<Paren> stack = new ArrayDeque<>();
        int openCommas = 0;
        for (int i = scanFrom; i < pos; i++) {
            char c = text.charAt(i);
            if (inSingle) {
                if (c == '\\') { i++; continue; }
                if (c == '\'') inSingle = false;
                if (c == '\n') inSingle = false;
                continue;
            }
            if (inDouble) {
                if (c == '\\') { i++; continue; }
                if (c == '"') inDouble = false;
                if (c == '\n') inDouble = false;
                continue;
            }
            if (c == '#') {
                int nl = text.indexOf('\n', i);
                if (nl < 0 || nl >= pos) break;
                i = nl;
                continue;
            }
            if (c == '\'') { inSingle = true; continue; }
            if (c == '"') { inDouble = true; continue; }
            if (c == '(') {
                stack.push(new Paren(i, 0));
            } else if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth = Math.max(0, depth - 1);
            } else if (c == ')') {
                if (!stack.isEmpty()) stack.pop();
            } else if (c == ',' && depth == 0 && !stack.isEmpty()) {
                Paren top = stack.pop();
                stack.push(new Paren(top.index(), top.commas() + 1));
            }
        }
        if (stack.isEmpty()) return null;
        Paren active = stack.peek();
        int openPos = active.index();
        commas = active.commas();

        // Extract callee name before openPos
        int end = openPos;
        while (end > 0 && Character.isWhitespace(text.charAt(end - 1))) end--;
        int nameStart = end;
        while (nameStart > 0 && isIdentChar(text.charAt(nameStart - 1))) nameStart--;
        if (nameStart == end) return null;
        String fnName = text.substring(nameStart, end);

        String objName = null;
        if (nameStart > 0 && text.charAt(nameStart - 1) == '.') {
            int oEnd = nameStart - 1;
            int oStart = oEnd;
            while (oStart > 0 && isIdentChar(text.charAt(oStart - 1))) oStart--;
            if (oStart < oEnd) objName = text.substring(oStart, oEnd);
        }

        Item match = findSignature(objName, fnName, text);
        if (match == null || match.signature() == null || match.signature().isEmpty()) return null;
        return new Calltip(match.label(), match.signature(), match.doc(), commas);
    }

    private static Item findSignature(String objName, String fnName, String text) {
        if (objName != null) {
            for (Item it : memberCandidates(objName, text)) {
                if (it.label().equals(fnName)) return it;
            }
            return null;
        }
        for (Item it : GLOBALS_AND_BUILTINS) {
            if (it.label().equals(fnName) && it.kind() == Kind.FUNCTION) return it;
        }
        for (Item it : extractLocalSymbols(text, text.length())) {
            if (it.label().equals(fnName) && it.kind() == Kind.FUNCTION) return it;
        }
        return null;
    }

    private static List<Item> memberCandidates(String objName, String text) {
        return switch (objName) {
            case "terrain" -> List.of("has_data","loaded","solid_y","surface_y","water_y","stats").stream().map(n->global(n,"","Terrain query")).toList();
            case "alignment" -> List.of("stations","zones","chunk","mode_at","deck_y","grade_steps").stream().map(n->global(n,"","Route query")).toList();
            case "geo" -> GEO_WRITABLE;
            case "geo1", "geo2" -> GEO_READONLY;
            case "math" -> MATH_MEMBERS;
            case "random" -> RANDOM_MEMBERS;
            default -> isNewGeoVar(text, objName) ? GEO_WRITABLE : List.of();
        };
    }

    private static boolean isNewGeoVar(String text, String varName) {
        return text.contains(varName + " = new_geo") || text.contains(varName + "=new_geo")
                || text.contains(varName + " = geo") || text.contains(varName + "=geo");
    }

    static List<Item> extractLocalSymbols(String text, int upTo) {
        Map<String, Item> found = new LinkedHashMap<>();
        for (PythonNode.Param p : PythonNode.parseParams(text)) {
            found.put(p.name(), new Item(p.name(), p.name(), p.type().name().toLowerCase(Locale.ROOT),
                    "Script parameter: " + p.label(), Kind.GLOBAL));
        }
        String[] lines = text.split("\r?\n", -1);
        for (String line : lines) {
            String trimmed = line.strip();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            if (trimmed.startsWith("def ")) {
                int paren = trimmed.indexOf('(');
                int endParen = paren >= 0 ? trimmed.indexOf(')', paren) : -1;
                if (paren > 4) {
                    String name = trimmed.substring(4, paren).strip();
                    if (isValidIdent(name)) {
                        String sig = endParen > paren ? trimmed.substring(4, endParen + 1) : name + "()";
                        found.put(name, new Item(name, name, sig, "Local function", Kind.FUNCTION));
                        if (endParen > paren + 1) {
                            for (String p : trimmed.substring(paren + 1, endParen).split(",")) {
                                String pn = p.split("=", 2)[0].strip();
                                if (isValidIdent(pn)) found.putIfAbsent(pn, local(pn));
                            }
                        }
                    }
                }
                continue;
            }
            if (trimmed.startsWith("for ")) {
                int inIdx = trimmed.indexOf(" in ");
                if (inIdx > 4) {
                    String targets = trimmed.substring(4, inIdx);
                    for (String t : targets.split(",")) {
                        String id = t.replace("(", "").replace(")", "").replace("[", "").replace("]", "").strip();
                        if (isValidIdent(id) && !id.equals("_")) found.putIfAbsent(id, local(id));
                    }
                }
                continue;
            }
            int eq = findSingleEquals(trimmed);
            if (eq > 0) {
                String lhs = trimmed.substring(0, eq).strip();
                for (String t : lhs.split(",")) {
                    String id = t.strip();
                    if (isValidIdent(id) && !id.equals("_")) found.putIfAbsent(id, local(id));
                }
            }
        }
        return new ArrayList<>(found.values());
    }

    private static int findSingleEquals(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\'') return -1;
            if (c == '=') {
                char prev = i > 0 ? s.charAt(i - 1) : 0;
                char next = i + 1 < s.length() ? s.charAt(i + 1) : 0;
                if (prev == '!' || prev == '<' || prev == '>' || prev == '=' || prev == '+' || prev == '-' || prev == '*' || prev == '/'
                        || next == '=') continue;
                return i;
            }
        }
        return -1;
    }

    private static List<Item> filterAndRank(List<Item> candidates, String prefix) {
        String low = prefix.toLowerCase(Locale.ROOT);
        List<Item> exactPrefix = new ArrayList<>();
        List<Item> ciPrefix = new ArrayList<>();
        List<Item> contains = new ArrayList<>();
        for (Item item : candidates) {
            String lbl = item.label();
            if (prefix.isEmpty() || lbl.startsWith(prefix)) exactPrefix.add(item);
            else if (lbl.toLowerCase(Locale.ROOT).startsWith(low)) ciPrefix.add(item);
            else if (lbl.toLowerCase(Locale.ROOT).contains(low)) contains.add(item);
        }
        List<Item> out = new ArrayList<>(exactPrefix.size() + ciPrefix.size() + contains.size());
        out.addAll(exactPrefix);
        out.addAll(ciPrefix);
        out.addAll(contains);
        return out;
    }

    private static List<Item> matchBlocks(String query, List<String> blockIds) {
        String q = query.toLowerCase(Locale.ROOT);
        String shortQ = q.startsWith("minecraft:") ? q.substring("minecraft:".length()) : q;
        List<Item> prefix = new ArrayList<>();
        List<Item> sub = new ArrayList<>();
        for (String id : blockIds) {
            String low = id.toLowerCase(Locale.ROOT);
            String path = low.startsWith("minecraft:") ? low.substring("minecraft:".length()) : low;
            if (q.isEmpty() || low.startsWith(q) || path.startsWith(shortQ)) {
                prefix.add(new Item(id, id, "block", "Minecraft block ID", Kind.BLOCK));
            } else if (path.contains(shortQ)) {
                sub.add(new Item(id, id, "block", "Minecraft block ID", Kind.BLOCK));
            }
        }
        List<Item> out = new ArrayList<>(40);
        for (Item it : prefix) { if (out.size() >= 40) break; out.add(it); }
        for (Item it : sub) { if (out.size() >= 40) break; out.add(it); }
        return out;
    }

    private record StringQuote(int quoteStart, int contentStart, String content) {}

    private static StringQuote activeStringQuote(String text, int pos) {
        int lineStart = text.lastIndexOf('\n', Math.max(0, pos - 1)) + 1;
        char quote = 0;
        int quoteAt = -1;
        for (int i = lineStart; i < pos; i++) {
            char c = text.charAt(i);
            if (quote == 0) {
                if (c == '#') return null;
                if (c == '"' || c == '\'') { quote = c; quoteAt = i; }
            } else {
                if (c == '\\') { i++; continue; }
                if (c == quote) { quote = 0; quoteAt = -1; }
            }
        }
        if (quote == 0) return null;
        return new StringQuote(quoteAt, quoteAt + 1, text.substring(quoteAt + 1, pos));
    }

    private static boolean followsBlockArg(String text, int quoteStart) {
        int lineStart = text.lastIndexOf('\n', Math.max(0, quoteStart - 1)) + 1;
        String before = text.substring(lineStart, quoteStart);
        return before.contains(".set(") || before.contains(".fill(") || before.contains("block");
    }

    private static boolean isIdentChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private static boolean isValidIdent(String s) {
        if (s == null || s.isEmpty()) return false;
        if (!Character.isLetter(s.charAt(0)) && s.charAt(0) != '_') return false;
        for (int i = 1; i < s.length(); i++) if (!isIdentChar(s.charAt(i))) return false;
        return true;
    }

    private static Item method(String name, String sig, String doc) { return new Item(name, name, sig, doc, Kind.METHOD); }
    private static Item func(String name, String sig, String doc) { return new Item(name, name, sig, doc, Kind.FUNCTION); }
    private static Item global(String name, String sig, String doc) { return new Item(name, name, sig, doc, Kind.GLOBAL); }
    private static Item module(String name, String sig, String doc) { return new Item(name, name, sig, doc, Kind.MODULE); }
    private static Item local(String name) { return new Item(name, name, "variable", "Local script variable", Kind.LOCAL); }
}
