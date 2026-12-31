from dump import *
from PIL import Image,ImageColor
from collections import Counter
p=root/'stage'/(sys.argv[1]+'.txt')
b={(int(x),int(y),int(z)):m.strip()[10:].split("[")[0] for x,y,z,m in map(str.split,p.open())}
bad=[(x,y,z,b[x,y+i,z]) for (x,y,z),m in b.items() if m in ("basalt","white_concrete_powder") for i in range(1,5) if b.get((x,y+i,z),"torch")!="torch"]
print("obstructions",len(bad),bad[:6],bad[-3:])
im=Image.new("RGB",(700,600),"#dec796")
for x,y,z in sorted(b,key=lambda p:p[1]):
 m=b[x,y,z]
 if m!='torch':im.putpixel((x+375,z+200),ImageColor.getrgb({'basalt':'#28374a','white_concrete_powder':'white','dirt':'#996341','iron_bars':'#56859e'}.get(m,'#929da7')))
im.save(p.with_suffix('.png'))
print(Counter(y for x,y,z in b))

roads={(x,y,z) for (x,y,z),m in b.items() if m in ('basalt','white_concrete_powder')}
groups=[]
while roads:
 q=[roads.pop()]
 for x,y,z in q:
  for u,v in [(1,0),(-1,0),(0,1),(0,-1)]:
   for j in [-1,0,1]:
    k=(x+u,y+j,z+v)
    if k in roads:
     roads.remove(k)
     q.append(k)
 groups.append(q)
for q in sorted(groups,key=len,reverse=True)[:6]:
 print(len(q),q[0],sorted(set(('east' if x>0 else 'west',z>0) if z<308 else ('south',x>0) for x,y,z in q if x in (-292,255) or z==308)))
