# Find mouths from continuing pavement. A side verge or an assembly
# boundary is not a portal. Keep the two elevations disjoint.
mouth={}
if not full:
    front={}
    owners={}
    if cf_mixed:
        for x,z in cells:
            owners[(x,z)]=cf_pick(x,z,cells[(x,z)])[0]
    for k in lanes:
        x,z=k
        h=cells[k]
        for u,v,d in dirs:
            p=(x+u,z+v)
            if p in cells or (p in under and h<5) or (p in grades and bottompass):
                continue
            if p in tops and abs(tops[p]-h)<=1:
                if cf_mixed and owners[k]!=cf_pick(p[0],p[1],h)[0]:
                    continue
                front[k]=True
                mouth[k]=0
                # Carry the fascia across the gutters and jambs at the same station.
                for side in [-1,1]:
                    for i in range(1,5):
                        q=(x+i*v*side,z+i*u*side)
                        if q not in cells or cells[q]!=h or (q[0]+u,q[1]+v) in cells:
                            break
                        if cf_mixed and owners[q]!=owners[k]:
                            break
                        front[q]=True
                        mouth[q]=0
                break
    # Propagate along the actual bore, including curved outside corners.
    for step in range(1,17):
        if not front:
            break
        nxt={}
        for x,z in front:
            for u,v in around:
                p=(x+u,z+v)
                if p in cells and p not in mouth and abs(cells[p]-cells[(x,z)])<=1:
                    if cf_mixed and owners[p]!=owners[(x,z)]:
                        continue
                    mouth[p]=step
                    nxt[p]=True
        front=nxt
    # Trace the outside sill on the daylight side for paired tapered wings.
    front={}
    for k in mouth:
        if mouth[k]<=5 and k in walls:
            jambs[k]=cells[k]
            if modes[source.get(k,k)]:
                deepJambs[k]=cells[k]
            x,z=k
            for u,v in around:
                p=(x+u,z+v)
                if p not in grades and p not in under and p in floors and p not in dam and p not in tops and abs(floors[p]+1-cells[k])<=1:
                    front[p]=True
    for step in range(14):
        if not front:
            break
        nxt={}
        for x,z in front:
            k=(x,z)
            if step>=wing.get(k,100):
                continue
            wing[k]=step
            for u,v in around:
                p=(x+u,z+v)
                if p not in grades and p not in under and p in floors and p not in dam and p not in tops and abs(floors[p]-floors[k])<=1:
                    nxt[p]=True
        front=nxt
