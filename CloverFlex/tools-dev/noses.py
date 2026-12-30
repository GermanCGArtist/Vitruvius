from join_check import loadb
b=loadb('scene_tunnel')
for vertical in (False,True):
 for side in (-1,1):
    for direction in (-1,1):
        for y,dist in [(4,1),(6,2),(7,5)]:
            def at(x,z):
                i,j=x*direction,z*side
                return b.get((j,y,i) if vertical else (i,y,j),'').startswith('minecraft:cobblestone_stairs')
            todo=[(192,18-dist)]
            seen=set(todo)
            for x,z in todo:
                for a,c in [(x+1,z),(x,z+1),(x,z-1)]:
                    if (a,c) not in seen and at(a,c):
                        seen.add((a,c))
                        todo.append((a,c))
                if (x-1,z) not in seen and x>192 and at(x-1,z):
                    seen.add((x-1,z))
                    todo.append((x-1,z))
            assert (192,18+dist) in seen,(vertical,side,direction,y,seen)
print("24 continuous stair runs around divider ends")
