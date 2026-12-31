"""Parameter definitions for DiamondFlex procedural HDA."""

# key -> (py_type, label, default, lo, hi, folder, unit, tooltip, widget, choices)
NUM_CONTROLS = {
    "hwy_lanes": ("int", "Highway_Lanes", 3, 2, 4, "Lanes", "lanes", "Driving lanes per direction on the straight mainline Autobahn (X-axis).", "SLIDER", None),
    "cross_lanes": ("int", "Crossroad_Lanes", 2, 1, 2, "Lanes", "lanes", "Driving lanes per direction on the perpendicular arterial crossroad (Z-axis).", "SLIDER", None),
    "ramp_lanes": ("int", "Ramp_Lanes", 1, 1, 2, "Lanes", "lanes", "Driving lanes on each of the four parallel slip ramps.", "SLIDER", None),
    "ramp_style": ("int", "Ramp_Style", 0, 0, 1, "Geometry", "", "Tight Urban uses a sculpted stone-brick/smooth-stone retaining wall right beside the highway; Sloped Embankment uses 1:1 dirt banks on both sides.", "CHOICE", ["Tight Urban (Retaining Wall)", "Sloped Embankment (1:1)"]),
    "cross_approach": ("int", "Crossroad_Approach", 0, 0, 1, "Geometry", "", "Use Crossroad_North_Y / Crossroad_South_Y target elevations, or force both ends flat at overpass level.", "CHOICE", ["Use End Heights (N/S)", "Stay Flat at Overpass"]),
    "cross_north_y": ("int", "Crossroad_North_Y", 0, 0, 16, "Geometry", "Y", "Target elevation of the North (-Z) crossroad end when Crossroad_Approach = Use End Heights.", "SLIDER", None),
    "cross_south_y": ("int", "Crossroad_South_Y", 0, 0, 16, "Geometry", "Y", "Target elevation of the South (+Z) crossroad end when Crossroad_Approach = Use End Heights.", "SLIDER", None),
    "ramp_grade": ("int", "Ramp_Grade", 12, 8, 16, "Geometry", "blocks/Y", "Horizontal run per 1-block elevation step along the climbing slip ramps (12 matches Inntal).", "SLIDER", None),
    "taper_len": ("int", "Taper_Length", 48, 24, 80, "Geometry", "blocks", "Length of the deceleration and acceleration lanes along the highway.", "SLIDER", None),
    "hwy_stub": ("int", "Highway_Stub", 16, 8, 32, "Geometry", "blocks", "Straight highway approach length beyond the outermost ramp taper.", "SLIDER", None),
    "dam_berm": ("int", "Dam_Berm", 2, 1, 4, "Geometry", "blocks", "Flat dirt berm width between the outer railing and the 1:1 embankment slope.", "SLIDER", None),
    "sw_off": ("int", "SW_Off_Offset", 0, -16, 16, "Quadrant Offsets", "blocks", "Signed station shift for the SW off-ramp (EB -> Crossroad). Positive moves away from crossing.", "SLIDER", None),
    "se_on": ("int", "SE_On_Offset", 0, -16, 16, "Quadrant Offsets", "blocks", "Signed station shift for the SE on-ramp (Crossroad -> EB). Positive moves away from crossing.", "SLIDER", None),
    "ne_off": ("int", "NE_Off_Offset", 0, -16, 16, "Quadrant Offsets", "blocks", "Signed station shift for the NE off-ramp (WB -> Crossroad). Positive moves away from crossing.", "SLIDER", None),
    "nw_on": ("int", "NW_On_Offset", 0, -16, 16, "Quadrant Offsets", "blocks", "Signed station shift for the NW on-ramp (Crossroad -> WB). Positive moves away from crossing.", "SLIDER", None),
    "clearance": ("int", "Clearance", 7, 5, 9, "Structure", "blocks", "Minimum vertical headroom between highway pavement and overpass bridge.", "SLIDER", None),
    "noise_fence": ("int", "Noise_Fence", 1, 0, 1, "Structure", "", "Continuous smooth_stone + iron_bars perimeter acoustic fence around the entire interchange.", "TOGGLE", None),
    "lighting": ("int", "Lighting", 1, 0, 1, "Structure", "", "Place periodic torches on median, flat berms, retaining-wall ledges, and hollow bank cavities (never on railings).", "TOGGLE", None),
    "heavymatics": ("int", "Heavymatics", 1, 0, 1, "Earthworks", "", "Emit Earthworks/DIG trench, Earthworks/CLEAR headroom, and Earthworks/PROTECT foundation regions.", "TOGGLE", None),
    "trench": ("int", "Trench", 1, 0, 1, "Earthworks", "", "Emit flared Earthworks/DIG trench excavation for the Autobahn mainline, rising slip ramps, and outer fences.", "TOGGLE", None),
    "trench_top": ("int", "Trench_Surface_Y", 12, 0, 48, "Earthworks", "blocks", "Fallback natural ground surface Y (local) for trench excavation when live terrain is not loaded.", "SLIDER", None),
    "trench_bench": ("int", "Trench_Bench", 2, 1, 6, "Earthworks", "blocks", "Flat margin outside the perimeter fence before the 1:1 trench cut slope begins.", "SLIDER", None),
    "draft": ("int", "Layout_Only", 0, 0, 1, "Preview", "", "Fast draft mode showing road surfaces and markings only (skips earthworks, barriers, and lights).", "TOGGLE", None),
}

# key -> (label, default_block_state, folder, tooltip)
BLOCK_CONTROLS = {
    "pavement": ("Pavement", "minecraft:basalt[axis=y]", "Materials", "Primary driving lane surface block."),
    "marking": ("Marking_Block", "minecraft:white_concrete_powder", "Materials", "Lane dividers, edge stripes, gore chevrons, and stop bars."),
    "subbase": ("Subbase_Block", "minecraft:stone_bricks", "Materials", "Roadbed subbase, retaining walls, and embankment backing."),
    "deck": ("Deck_Block", "minecraft:smooth_stone", "Materials", "Bridge deck slab, abutments, H-frame piers, retaining wall ribs, and fence posts."),
    "verge": ("Verge_Block", "minecraft:dirt", "Materials", "Central median, flat berms, outer verges, and embankment skin."),
}
