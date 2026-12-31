from collections import Counter
from pathlib import Path
import sys
from PIL import Image,ImageColor
d=Path(__file__).resolve().parents[1]/'stage'
def read(name):
 c={}
 for l in (d/(name+'.txt')).read_text().splitlines():
    x,y,z,m=l.split()
    c[int(x),int(y),int(z)]=m.split('[')[0].split(':')[-1]
 return c
name=sys.argv[1] if len(sys.argv)>1 else 'default'
c=read(name)
print(Counter(c.values()))
mx=max(abs(x) for x,y,z in c)
mz=max(abs(z) for x,y,z in c)
for m in ['iron_bars','stone_brick_wall']:
 ends=[]
 for (x,y,z),b in c.items():
    if b!=m or abs(x)>=mx or abs(z)>=mz:continue
    if sum(any(c.get((x+u,y+w,z+v)) in (m,'smooth_stone') for w in (-1,0,1)) for u,v in [(1,0),(0,1),(-1,0),(0,-1)])<2:ends.append((x,y,z))
 print(m,len(ends),ends[:10])
colors=dict(basalt='#414954',white_concrete_powder='#fffde7',dirt='#946643',stone_bricks='#727278',smooth_stone='#afb4b4',torch='#ffd672')
im=Image.new('RGB',(601,601),'#172431')
for (x,y,z),m in sorted(c.items(),key=lambda i:i[0][1]):im.putpixel((x+300,z+300),ImageColor.getrgb(colors.get(m,'#90a4ae')))
im.save(d/(name+'.png'))
