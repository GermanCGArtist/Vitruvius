# A painted span uses the same pier builder as the elevated asset.
# Build banks from their outer sill, following each local normal.
banks={}
if cf_mixed:
    # Build one hollow shell from the full footprint. Each exposed
    # edge, including the median and both ends, needs a return.
    skin={}
    slopes={}
    bases={}
    for x,z in footprint:
        y=footprint[(x,z)]+1
        if abs(x)<=29+dx and abs(z)<B:
            continue
        m=geo1.get(x,y,z)
        rid,st,mode=cf_pick(x,z,y)
        if mode=="AUTO" and (routes.value(rid,"embankment_depth",st,0.0)>0 or routes.value(rid,"embankment_slope",st,1.0)!=1):
            mode="EMBANKMENT"
        if mode=="RETAINED_TRENCH" and m=="minecraft:diamond_block":
            g=routes.fallback_y(cutheight)
            if terrain.has_data and terrain.loaded(x,z):
                t=terrain.solid_y(x,z)
                if t is not None:
                    g=t
            if g>y:
                geo.fill(x,y,z,x,g,z,edge)
                geo.set(x,g,z,deck)
            continue
        if mode!="EMBANKMENT":
            continue
        ground=routes.fallback_y(-pierdepth if viaduct else 0)
        if terrain.has_data and terrain.loaded(x,z):
            actual=terrain.solid_y(x,z)
            if actual is not None:
                ground=actual
        base=routes.embankment_base(rid,st,y,ground)[0]
        slope=max(0.5,min(4.0,routes.embankment_slope(rid,st)))
        base=max(y-96,min(y-1,base))
        skin[(x,z)]=y-1
        bases[(x,z)]=base
        slopes[(x,z)]=slope
    # Propagate the exposed outline as complete rings, including the
    # abutment under the next deck. Separate rays leave fins on bends.
    front={}
    for k in skin:
        x,z=k
        for u,v in around:
            if (x+u,z+v) not in skin:
                front[k]=(skin[k]+1,bases[k],slopes[k])
                break
    for i in range(1,385):
        if not front:
            break
        nxt={}
        for x,z in front:
            start,base,slope=front[(x,z)]
            H=max(base,start-int(math.ceil(i/slope)))
            for u,v in around:
                X=x+u
                Z=z+v
                k=(X,Z)
                if k in skin or abs(X)>E+dx or abs(Z)>E+dz or (abs(X)<=29+dx and abs(Z)<B):
                    continue
                level=H
                if k in footprint:
                    if cf_mode(X,Z,footprint[k]+1)!="BRIDGE":
                        continue
                    level=min(H,footprint[k]-1)
                    if level<base:
                        continue
                if level<=banks.get(k,-1000):
                    continue
                banks[k]=level
                bases[k]=base
                if H>base:
                    nxt[k]=(start,base,slope)
        front=nxt
    for k in banks:
        skin[k]=banks[k]
    for k in skin:
        X,Z=k
        H=skin[k]
        lo=H-1 if k in banks else H
        for u,v,d in dirs:
            other=(X+u,Z+v)
            lo=min(lo,skin.get(other,bases[k]-1))
        if k in banks:
            if geo.has(X,H,Z):
                continue
            geo.fill(X,lo,Z,X,H-1,Z,edge)
            geo.set(X,H,Z,dirt)
            geo.add_to_group("Earthworks/dirt",X,H,Z)
        elif lo<H:
            geo.fill(X,lo,Z,X,H,Z,edge)
