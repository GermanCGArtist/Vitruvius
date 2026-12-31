from dump import *
from collections import Counter
def loadb(n):
 return {tuple(map(int,l.split()[:3])):l.split()[3] for l in (root/'stage'/(n+'.txt')).read_text().splitlines()}
def pillars(b):
 walls={(x,y,z) for (x,y,z),m in b.items() if m=='minecraft:smooth_stone' and all(b.get((x,y+i,z))==m for i in [1,2,3,4]) and (x,y-1,z) not in b}
 sizes=[]
 while walls:
    q=[walls.pop()]
    for x,y,z in q:
        for u,v in [(1,0),(-1,0),(0,1),(0,-1)]:
            for h in [-1,0,1]:
                k=x+u,y+h,z+v
                if k in walls:
                    q.append(k)
                    walls.remove(k)
    sizes.append((len(q),q[0]))
 print('smallest connected wall',min(sizes))
 assert min(sizes)[0]>=5
if __name__=='__main__':
 from seams import leaks
 from bore_shape import verify
 for n in ['scene_tunnel','shifted42']:
    pillars(loadb(n))
    verify(n)
    leaks(n)
