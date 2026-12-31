from pathlib import Path
import sys
for p in (Path(__file__).resolve().parents[1]/'stage').glob('viaduct*.txt'):
 lanes,depth,span=map(int,p.stem[7:].split('_'))
 b={tuple(map(int,l.split()[:3])):l.split()[3] for l in p.read_text().splitlines()}
 assert not Path(str(p)+'.regions').read_text().strip()
 assert min(y for x,y,z in b)==-depth
 assert not any('dirt' in m for m in b.values())
 assert not any(m=='minecraft:torch' and (x,y-1,z) not in b for (x,y,z),m in b.items())
 for side in [-1,1]:
  for x in [-26,-18,-12,-4,4,12,18,26]:
   assert all((x,y,side*(31+4*(lanes-2))) in b for y in range(-depth,10))
 feet={(x,z) for x,y,z in b if y==-depth}
 assert all(any(x*i>40 and z*j>40 for x,z in feet) for i in [-1,1] for j in [-1,1])
 road={(x,y,z) for (x,y,z),m in b.items() if 'basalt' in m or 'white_concrete' in m}
 assert all((x,y-1,z) in b for x,y,z in road)
 bad=[(x,y,z) for x,y,z in road if any((x,y+i,z) in b and 'torch' not in b[x,y+i,z] for i in range(1,6))]
 print(p.name,len(feet),'footing blocks',len(road),'road',len(bad),'blocked',bad[:4])
 assert not bad
 assert not any('emerald_block' in m or 'diamond_block' in m for m in b.values())
 for x,y,z in b:
  if abs(z)<2 and (abs(x)>29 or y<6):
   assert any(abs(abs(x)-c)<=1 for c in [4,12,18,26]) and (z==0 or y<=1-depth),(x,y,z)
  assert not (abs(x)<2 and (abs(z)>29+4*(lanes-2) or y>=6)),(x,y,z)
 for side in (-2,2):
  for i in range(-274,275):
   assert (i,1,side) in b and (i,2,side) in b
   assert any('iron_bars' in b.get((side,y,i),'') or ('smooth_stone' in b.get((side,y,i),'') and 'smooth_stone' in b.get((side,y+1,i),'')) for y in range(1,12))
 for side in (-1,1):
  z=side*(31+4*(lanes-2))
  for x in [-26,-18,-12,-4,4,12,18,26]:
   assert all(b[x,y,z]=='minecraft:smooth_stone' for y in range(2-depth,10))
  for z in range(-60,61):
   for x in [2*side,29*side]:
    assert all(b[x,y,z]=='minecraft:smooth_stone' or 'iron_bars' in b[x,y,z] for y in [11,12])
    assert 'cobblestone_stairs' in b[x,9,z] and 'half=top' in b[x,9,z]
 for (x,y,z),m in b.items():
  if 'iron_bars' not in m:continue
  for i,j,name in [(1,0,'east'),(-1,0,'west'),(0,1,'south'),(0,-1,'north')]:
   v=b.get((x+i,y,z+j),'')
   assert (name+'=true' in m)==('iron_bars' in v or v=='minecraft:smooth_stone'),(x,y,z,m,v)
 print('trim',sum('cobblestone_stairs' in m for m in b.values()),'bars',sum('iron_bars' in m for m in b.values()))

 for x in [-26,-18,-12,-4,4,12,18,26]:
  assert all(b[x,y,0]=='minecraft:smooth_stone' for y in range(2-depth,10))
  for z in [-1,1]:
   assert all((x,y,z) not in b for y in range(0,8))
 for (x,y,z),m in b.items():
  if 'cobblestone_stairs' in m:
   i,j={'north':(0,-1),'south':(0,1),'east':(1,0),'west':(-1,0)}[m.split('facing=')[1].split(',')[0]]
   assert b.get((x+i,y,z+j)) in ('minecraft:smooth_stone','minecraft:cobblestone','minecraft:stone_bricks'),(x,y,z)

 for i in range(-274,275):
  for side in (-2,2):
   for x,z,h in [(i,side,0),(side,i,max(0,10-max(0,abs(i)-4*(lanes-2)-96)*10//62))]:
    for j in (1,2):
     assert (b[x,h+j,z]=='minecraft:smooth_stone')==(i%8==0),(i,x,z,h,j)
 assert not any('lapis' in m for m in b.values())
