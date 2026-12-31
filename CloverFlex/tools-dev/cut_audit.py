from dump import *
from collections import Counter,defaultdict
out=root/'stage/cutting.txt'
s=(root/'tools-dev/cutting_check.py').read_text()
exec(s[s.index("b={"):s.index('bad=')])
cuts=defaultdict(set)
overlap=0
for l in Path(str(out)+'.regions').read_text().splitlines():
 x,y,z,X,Y,Z=map(int,re.findall(r'[xyz]=(-?\d+)',l))
 for i in range(x,X):
  for j in range(z,Z):
   col=cuts[i,j]
   overlap+=len(col.intersection(range(y,Y)))
   col.update(range(y,Y))
print('overlaps',overlap)
roads={(x,z):y for (x,y,z),m in b.items() if m in ('basalt','white_concrete_powder')}
roof={(x,z) for (x,z),y in roads.items() if any((x,y+i,z) in b for i in range(5,10))}
gaps=[(x,z) for x,z in roads if (x,z) not in roof and all(any((x+i*u,z+i*v) in roof for i in range(1,14)) for u,v in [(1,0),(-1,0),(0,1),(0,-1)])]
print('gaps',len(gaps),gaps[:6])
bad=[(x,z) for (x,z),h in roads.items() if (x,z) in cuts and (x,z) not in roof and 17 in cuts[x,z] and not set(range(h+1,18))<=cuts[x,z]]
print('terrain',len(bad),bad[:6])
assert not gaps and not bad
for x in range(-246,-232):
 for z in range(5,18):
  assert set(range(1,18))<=cuts[x,z],(x,z)
print("continuous excavation through the deep portal")

# EB exits 79 blocks before WB. The WB median wall and crown must continue.
for x in range(-260,-180):
 assert all((x,y,-1) in b for y in range(1,6)),x
 for z in range(-12,-1):
  assert any((x,y,z) in b for y in range(4,10)),(x,z)
print("staggered portals sealed")
