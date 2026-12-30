from dump import *
from collections import Counter
def inspect(name):
    f=root/'stage'/(name+'.txt')
    b={tuple(map(int,l.split()[:3])):l.split()[3] for l in f.read_text().splitlines()}
    assert not any(any(t in m for t in ['iron_bars','stone_brick_wall','sea_lantern','dirt']) for m in b.values())
    road={k for k,m in b.items() if 'basalt' in m or 'white_concrete' in m}
    bad=[k for k in road for x,y,z in [k] if any((x,y+j,z) in b for j in range(2,6)) or not any((x,y+j,z) in b for j in [6,7])]
    print('headroom',len(road),len(bad),bad[:4])
    assert not bad
    vol=0
    for line in f.with_suffix('.txt.regions').read_text().splitlines():
        x,y,z,X,Y,Z=map(int,re.findall(r'[xyz]=(-?\d+)',line))
        assert Y<=20
        vol+=(X-x)*(Y-y)*(Z-z)
    print('volume',vol)
    for i in range(-274,275):
        h=max(0,10-max(0,abs(i)-98)*10//62)
        for j in range(1,5):
            assert b.get((1,h+j,i))=='minecraft:smooth_stone',(i,h,j)
            assert b.get((i,j,1))=='minecraft:smooth_stone',(i,j)
if __name__=='__main__':inspect('tunnel42_17')
