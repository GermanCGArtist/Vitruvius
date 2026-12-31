from pathlib import Path
import sys
p=Path(__file__).resolve().parents[1]/'stage'/('mixed'+sys.argv[1]+'.txt')
g={}
for l in p.read_text().splitlines():
 x,y,z,m=l.split()
 g[int(x),int(y),int(z)]=m
r=int(sys.argv[1][-1])*4+21
assert all(g[x,10,z]=='minecraft:dirt' for z in range(-r,r+1) for x in [-2,0,2])
assert all(g[x,9,z]=='minecraft:stone_bricks' for z in range(-r,r+1) for x in range(-29,30))
caps={(x,z) for (x,y,z),m in g.items() if 'slab[type=bottom]' in m}
walls={(x,z) for x,z in caps if any(g.get((x,y,z))=='minecraft:stone_bricks' for y in range(2,7))}
while walls:
 q=[walls.pop()]
 for x,z in q:
  for t in [(x+1,z),(x-1,z),(x,z+1),(x,z-1)]:
   if t in walls:
    walls.remove(t)
    q.append(t)
 if len(q)>3:
  # Flood through full wall blocks at mid-height to the actual bore.
  seen=set(q)
  for a,b in q:
   for t in [(a+1,b),(a-1,b),(a,b+1),(a,b-1)]:
    if t not in seen and g.get((t[0],4,t[1])) in ('minecraft:stone_bricks','minecraft:smooth_stone'):
     seen.add(t)
     q.append(t)
  print(len(seen),sorted(seen)[0])
  assert len(seen)>50, "detached wing"
