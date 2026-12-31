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
