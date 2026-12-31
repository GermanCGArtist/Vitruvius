from collections import deque
def illuminate(cells,soil,steps):
    offsets=[(x,0,z) for x,z in steps]+[(0,1,0),(0,-1,0)]
    levels={}
    def spread(seeds):
        q=deque(seeds)
        for k in q:levels[k]=14
        while q:
            x,y,z=q.popleft()
            n=levels[x,y,z]-1
            if n<=0:continue
            for u,w,v in offsets:
                k=x+u,y+w,z+v
                if 0<=k[1]<=14 and k not in cells and levels.get(k,0)<n:
                    levels[k]=n
                    q.append(k)
    targets=set()
    for (x,y,z),(p,m) in list(cells.items()):
        k=x,y+1,z
        if k in cells or m.startswith(('rail','panel','curb','light')):continue
        targets.add(k)
        if m=='stripe' and p!='A8' and (x%8==0 if p=='A94' or (p in ('Loops','Direct') and abs(x)>abs(z)) else z%8==0):
            if any(cells.get((x+u,y,z+v),('',''))[1].startswith(('curb','edge','post')) for u,v in steps):
                cells[k]=p,'light'
    for x,y,z in soil:
        if y<=0 and (x,0,z) not in cells:targets.add((x,0,z))
    spread(k for k,(_,m) in cells.items() if m=='light')
    def mat(k):
        x,y,z=k
        return cells.get((x,y-1,z),('Banks',''))[1]
    for k in sorted(targets,key=lambda k:(mat(k) in ('road','stripe'),k)):
        if k in levels:continue
        x,y,z=k
        if mat(k)=='road':
            choices=[(x+u,y,z+v) for u in range(-6,7) for v in range(-6,7) if (x+u,y,z+v) in targets and mat((x+u,y,z+v))=='stripe']
            for a in sorted(choices,key=lambda a:abs(a[0]-x)+abs(a[2]-z)):
                if a not in cells:
                    cells[a]=cells[a[0],y-1,a[2]][0],'light'
                    spread([a])
                    if k in levels:break
            assert k in levels,k
            continue
        if not mat(k):cells[x,y-1,z]='Banks','base'
        cells[k]=cells[x,y-1,z][0],'light'
        spread([k])
    lights=[k for k,(_,m) in cells.items() if m=='light']
    assert all(mat(k) for k in lights)
    levels.clear()
    spread(lights)
    assert targets<=levels.keys()
    print(len(lights),'torches,',len(targets),'surface and cavity positions checked, minimum light',min(levels[k] for k in targets))


