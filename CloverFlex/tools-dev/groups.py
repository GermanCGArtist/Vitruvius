torch="minecraft:torch"
# Each block has exactly one component path. Preserve directional states.
paths={}
for x,y,z,m in geo.blocks():
    if m not in paths:
        kind=m.split("[")[0].split(":")[-1]
        category="Structure"
        if m==road or m==paint:
            category="Roadway"
        elif m==dirt or m==edge:
            category="Earthworks"
        elif kind in ["iron_bars","stone_brick_wall","stone_brick_stairs"]:
            category="Barriers"
        elif m==torch or kind=="wall_torch":
            category="Lighting"
        paths[m]=category+"/"+kind
    geo.add_to_group(paths[m],x,y,z)
