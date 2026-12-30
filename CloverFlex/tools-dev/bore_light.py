from dump import *
from collections import deque,Counter
def test(name):
    b={tuple(map(int,l.split()[:3])):l.split()[3] for l in (root/'stage'/(name+'.txt')).read_text().splitlines()}
    paths={(x,y+1,z) for (x,y,z),m in b.items() if 'basalt' in m or 'white_concrete' in m}
    lit={k for k,m in b.items() if 'torch' in m}
    queue=deque((k,14) for k in lit)
    while queue:
        (x,y,z),a=queue.popleft()
        if a<2:continue
        for p in [(x+1,y,z),(x-1,y,z),(x,y+1,z),(x,y-1,z),(x,y,z+1),(x,y,z-1)]:
            if p not in lit and p not in b:
                lit.add(p)
                queue.append((p,a-1))
    dark=paths-lit
    print(name,len(dark),Counter((abs(x)//20,abs(z)//20) for x,y,z in dark).most_common(10),sorted(dark)[:6])
    for y in range(9,-1,-1):
        print(''.join(dict(smooth_stone='S',stone_bricks='b',white_concrete_powder='w',basalt='a',stone_brick_stairs='g',cobblestone_stairs='c',smooth_stone_slab='_',wall_torch='T').get(b.get((60,y,z),'x: ').split(':')[1].split('[')[0],'?') for z in range(-32,33)))
    assert not dark
if __name__=='__main__':test('scene_tunnel')
