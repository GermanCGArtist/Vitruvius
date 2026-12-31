from inspect_build import c
from collections import Counter,deque
q=deque(k for k,m in c.items() if m=='torch')
levels=set(q)
for _ in range(13):
 for j in range(len(q)):
    x,y,z=q.popleft()
    for i,h,k in [(1,0,0),(-1,0,0),(0,0,1),(0,0,-1),(0,1,0),(0,-1,0)]:
        t=x+i,y+h,z+k
        if t[1]>=0 and t not in c and t not in levels:
            levels.add(t)
            q.append(t)
dark=[(x,y,z,m) for (x,y,z),m in c.items() if m not in ('torch','stone_brick_wall','stone_brick_stairs','iron_bars') and (x,y+1,z) not in c and (x,y+1,z) not in levels]
print('dark',Counter(k[-1] for k in dark),dark[:4])
print('cavity',sum((x,0,z) not in levels and (x,0,z) not in c and (x,-1,z) not in c for x,z in {(x,z) for x,y,z in c if y>1}))
