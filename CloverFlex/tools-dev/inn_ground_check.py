from dump import *
from collections import defaultdict
for test in sys.argv[1:]:
 p=root/('stage/'+test+'.txt')
 boxes=defaultdict(list)
 for l in Path(str(p)+'.regions').open():
  x,y,z,X,Y,Z=map(int,re.findall(r'[xyz]=(-?\d+)',l))
  for i in range(x,X):
   for j in range(z,Z):boxes[i,j].append((y,Y-1))
 b={(int(x),int(y),int(z)):m for x,y,z,m in map(str.split,p.open())}
 roads=[k for k,m in b.items() if 'basalt' in m or 'white_concrete' in m]
 bad=[(x,y,z) for x,y,z in roads if not any(a<=y<=c for a,c in boxes[x,z])]
 low=[(x,y,z) for x,y,z in roads if not any((x,y+i,z) in b for i in range(4,11)) and not any(c>=y+30 for a,c in boxes[x,z])]
 blocked=[(x,y,z) for x,y,z in roads if any('torch' not in b.get((x,y+i,z),'torch') for i in range(1,5))]
 print(test,len(roads),'missed',len(bad),bad[:2],'low',len(low),low[:2],'blocked',len(blocked),blocked[:2])
 if test=='cut_new':
  print('portal',boxes[10,200],'crossing',boxes[0,28],'verge',boxes[-73,65])
  print('seams',[(x,z) for x,y,z in roads if 134<z<185 and not any((x,y+i,z) in b for i in range(5,11))][:6])
  assert roads and not bad and not low and not blocked
  assert all(any(c>=40 for a,c in boxes[k]) for k in [(10,200),(0,28),(-73,65)])
  assert all(any((x,y+i,z) in b for i in range(5,11)) for x,y,z in roads if 134<z<185)
