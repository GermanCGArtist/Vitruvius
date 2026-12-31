from dump import *
from collections import Counter
def audit(name):
 f=root/'stage'/(name+'.txt')
 b={tuple(map(int,l.split()[:3])):l.split()[3] for l in f.read_text().splitlines()}
 exposed=[]
 total=0
 vol=0
 for line in f.with_suffix('.txt.regions').read_text().splitlines():
    x,y,z,X,Y,Z=map(int,re.findall(r'[xyz]=(-?\d+)',line))
    vol+=(X-x)*(Y-y)*(Z-z)
    if 'CLEAR' in line:
        for i in range(x,X):
            for j in range(z,Z):
                for h in range(y,Y):
                    if (i,h,j) not in b:
                        total+=1
                        if (i,h-1,j) not in b and (i,h-2,j) in b:pass
 print(vol,total)
 for (x,y,z),m in b.items():
    if 'torch' in m:assert b[x,y-1,z].split('[')[0] in ['minecraft:basalt','minecraft:white_concrete_powder','minecraft:smooth_stone']
 print(Counter(b[x,y-1,z] for (x,y,z),m in b.items() if 'torch' in m))
 print(Counter(m for m in b.values() if 'brick_stairs' in m))
if __name__=='__main__':audit('scene_tunnel')
