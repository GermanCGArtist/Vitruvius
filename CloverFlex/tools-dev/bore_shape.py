from bore_light import *
def verify(name):
 b={tuple(map(int,l.split()[:3])):l.split()[3] for l in (root/'stage'/(name+'.txt')).read_text().splitlines()}
 dirs=dict(north=(0,-1),south=(0,1),east=(1,0),west=(-1,0))
 for (x,y,z),m in b.items():
    if 'torch' in m:
        assert m=='minecraft:torch' and b[x,y-1,z].split('[')[0] in ['minecraft:basalt','minecraft:white_concrete_powder','minecraft:smooth_stone']
    if 'wall_torch' in m:
        u,v=dirs[re.search('facing=([a-z]+)',m)[1]]
        assert b.get((x-u,y,z-v)) in ['minecraft:smooth_stone','minecraft:stone_bricks'],(x,y,z,m,b.get((x-u,y,z-v)))
 for i in range(-175,176):
    h=max(0,10-max(0,abs(i)-98)*10//62)
    for s in [-1,1]:
        for j in range(1,5):
            assert b.get((i,j,s*18))=='minecraft:smooth_stone',(i,j,s)
            assert b.get((s*18,h+j,i))=='minecraft:smooth_stone',(i,j,s)
 for y in range(4,9):
    for lo,hi in [(1,18),(18,30)]:
        row=[b.get((60,y,z),'').split('[')[0] for z in range(lo,hi+1)]
        assert row==row[::-1],row
 print('supports, separators, mirrored arches passed')
if __name__=='__main__':verify('scene_tunnel')
