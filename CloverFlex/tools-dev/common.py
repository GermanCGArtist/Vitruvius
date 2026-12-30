import math
dx=(upper-2)*4
dz=(lower-2)*4
B=43+dz
E=274
road="minecraft:basalt[axis=y]"
paint="minecraft:white_concrete_powder"
edge="minecraft:stone_bricks"
dirt="minecraft:dirt"
deck="minecraft:smooth_stone"
dirs=[(1,0,"east"),(-1,0,"west"),(0,1,"south"),(0,-1,"north")]
around=[(1,0),(-1,0),(0,1),(0,-1),(1,1),(1,-1),(-1,1),(-1,-1)]
CF_MODES=["AUTO","AT_GRADE","EMBANKMENT","BRIDGE","OPEN_CUTTING","RETAINED_TRENCH","LOW_TUNNEL","DEEP_TUNNEL"]
def cf_route_for(x,z,y):
    if y>=8 and abs(x)<=29+dx and abs(z)<=E+dz:
        return ("A99.NB" if x>=0 else "A99.SB", float(z+E+dz))
    if abs(z)<=29+dz and abs(x)<=E+dx:
        return ("A94.EB" if z>=0 else "A94.WB", float(x+E+dx))
    if abs(x)<=29+dx and abs(z)<=E+dz:
        return ("A99.NB" if x>=0 else "A99.SB", float(z+E+dz))
    if abs(x)<=120+dx and abs(z)<=120+dz:
        q=("N" if z<0 else "S")+("W" if x<0 else "E")
        return ("Loop_"+q, float(abs(x)+abs(z)))
    q=("N" if z<0 else "S")+("W" if x<0 else "E")
    return ("Direct_"+q, float(abs(x)+abs(z)))
def cf_mode(x,z,y):
    if not routes.has_paint:
        return "AUTO"
    rid,s=cf_route_for(x,z,y)
    return routes.mode(rid,s,"AUTO")
def cf_deck_y(rid,s,default_y):
    if not routes.has_paint:
        return default_y
    return int(round(routes.deck_y(rid,s,default_y)))
def cf_axis_y(vertical,a,sign,default_y):
    if not routes.has_paint:
        return default_y
    use_legacy=routes.elevation_param("use_legacy",1)
    y=default_y if use_legacy else int(routes.solve_axis_y(vertical,a,E,sign))
    rid=("A99.NB" if sign>0 else "A99.SB") if vertical else ("A94.EB" if sign>0 else "A94.WB")
    s=float(E+dz+sign*a) if vertical else float(E+dx+sign*a)
    off=routes.value(rid,"grade_offset",s,0.0)
    return int(round(y+off))
