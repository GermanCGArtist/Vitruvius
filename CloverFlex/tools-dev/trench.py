for k in apron:
        cuts[k]=apron[k]
    if trench and not full:
        # Seed the cut from the fence sill at actual road grade, never the bank toe.
        front={}
        eff_cut_t=routes.fallback_y(cutheight)
        for x,y,z,m in geo1.blocks():
            if (x,z) not in covered and (x,z) not in under and m==deck and geo1.get(x,y-1,z)==edge:
                if cf_mixed and cf_mode(x,z,y) not in ["AUTO","OPEN_CUTTING"]:
                    continue
                cap=geo1.get(x,y+1,z)
                if cap is not None and ("iron_bars" in cap or cap==deck):
                    front[(x,z)]=y
        # A retaining wing holds terrain at coping height. Starting a
        # second trench from the buried fence footing exposes its back.
        for k in portalCuts:
            front[k]=portalCuts[k]-1
        # Propagate from the daylight apron and both edges of an open upper deck.
        for k in apron:
            front[k]=apron[k]
        if under:
            for sign in [-1,1]:
                for z in range(1-B,B):
                    k=(sign*(29+dx),z)
                    if k not in covered and floors.get(k,0)>=8:
                        front[k]=10
        # Allow a two-block landing after each eight lifts on deep cuts.
        limit=64 if terrain.has_data else max(1,eff_cut_t)
        for step in range(1,limit+2*(limit//8)+bench+2):
            if len(front)==0:
                break
            nxt={}
            for col in front:
                x,z=col
                h=front[col]
                if step>bench and (step-bench-1)%10<8:
                    h=h+1
                for u,v in around:
                    X=x+u
                    Z=z+v
                    k=(X,Z)
                    if k in under:
                        continue
                    if abs(X)>E+dx or abs(Z)>E+dz or h>=cuts.get(k,1000):
                        continue
                    # A suspended deck can have a lower road trench beneath it.
                    if k not in covered and k in floors and k not in dam and not (not under and abs(X)<=29+dx and abs(Z)<B and floors[k]>=8):
                        continue
                    # Narrow vertical retaining walls when RETAINED_TRENCH is painted.
                    if routes.has_paint and step>2 and cf_mode(X,Z,h)=="RETAINED_TRENCH":
                        continue
                    g=eff_cut_t
                    if terrain.has_data and terrain.loaded(X,Z):
                        actual=terrain.solid_y(X,Z)
                        if actual is not None:
                            g=actual
                    # Carry a continuous grade over the lining, even over
                    # unbuilt verge columns inside the tunnel footprint.
                    level=max(h,covered.get(k,-100))
                    if level<g and level<cuts.get(k,1000):
                        cuts[k]=level
                        nxt[k]=level
            front=nxt
    for k in cuts:
        if k in covered:
            x,z=k
            surface=eff_cut
            if terrain.has_data and terrain.loaded(x,z):
                actual=terrain.solid_y(x,z)
                if actual is not None:
                    surface=actual
            lo=covered[k]+1 if k in apron and covered[k]!=-100 else max(cuts[k],covered[k])+1
            if lo<=surface:
                key=("DIG",lo,surface,z)
                if key not in rows:
                    rows[key]=[]
                rows[key].append(x)
        elif k not in dam:
            floors[k]=cuts[k]+1
