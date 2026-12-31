# Explicit open cuts need daylight even without a captured terrain swath.
if not full and (not viaduct or cf_mixed):
    rim={}
    for k in floors:
        x,z=k
        y=tops.get(k,floors[k]+1)
        mode=cf_mode(x,z,y)
        crossing=abs(x)<=14 and abs(z)<B
        if k in dam or k in covered or k in under:
            continue
        if not crossing and mode not in ["OPEN_CUTTING","AT_GRADE"] and k not in wing:
            continue
        top=y+max(16,cutmin,clearance)
        if terrain.has_data and terrain.loaded(x,z):
            actual=terrain.surface_y(x,z)
            if actual is not None:
                top=max(actual,y+cutmin,y+clearance)
        openTop[k]=top
        for u,v in around:
            if (x+u,z+v) not in floors or (x+u,z+v) in dam:
                rim[k]=y
                break
    visited={}
    for step in range(1,84+bench):
        if not rim:
            break
        nxt={}
        for x,z in rim:
            h=rim[(x,z)]
            if step>bench and (step-bench-1)%10<8:
                h+=1
            for u,v in around:
                X=x+u
                Z=z+v
                k=(X,Z)
                if (k in floors and k not in dam) or k in covered or k in under or k in portalCuts or dam.get(k,-100)>h or h>=visited.get(k,1000):
                    continue
                if cf_mode(X,Z,h) not in ["AUTO","OPEN_CUTTING","AT_GRADE","EMBANKMENT"]:
                    continue
                top=openTop[(x,z)]
                if terrain.has_data and terrain.loaded(X,Z):
                    actual=terrain.surface_y(X,Z)
                    if actual is not None:
                        top=max(actual,cutmin)
                if top<=h:
                    continue
                visited[k]=h
                openTop[k]=top
                cuts[k]=min(h,cuts.get(k,1000))
                nxt[k]=h
        rim=nxt
