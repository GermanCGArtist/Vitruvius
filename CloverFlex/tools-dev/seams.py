from dump import *
from collections import Counter
def leaks(name):
 f=root/'stage'/(name+'.txt')
 b={tuple(map(int,l.split()[:3])):l.split()[3] for l in f.read_text().splitlines()}
 c=set()
 for line in f.with_suffix('.txt.regions').read_text().splitlines():
    x,y,z,X,Y,Z=map(int,re.findall(r'[xyz]=(-?\d+)',line))
    for i in range(x,X):
        for j in range(z,Z):
            for h in range(y,Y):c.add((i,h,j))
 gaps=[]
 for i,h,j in c:
    m=b.get((i,h,j),'')
    # Air includes the underside of an inverted stair or top slab. Test
    # every side conservatively even where the high side blocks sight.
    head=not m or 'torch' in m or 'half=top' in m or 'type=top' in m
    if head and abs(i)<276 and abs(j)<276:
        for u,v in [(0,1),(1,0),(-1,0),(0,-1)]:
            if (i+u,h,j+v) not in c:gaps.append((i,h,j,u,v))
 print(name,len(gaps),Counter(h for i,h,j,u,v in gaps),sorted(gaps)[:10])
 assert not gaps and not set(b)-c
if __name__=='__main__':leaks('scene_tunnel')
