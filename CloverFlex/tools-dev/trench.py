if trench and not full:
        # Seed the cut from the fence sill at actual road grade, never the bank toe.
        front={}
        eff_cut_t=routes.fallback_y(cutheight)
        for x,y,z,m in geo1.blocks():
            if (x,z) not in covered and m==deck and geo1.get(x,y-1,z)==edge:
                cap=geo1.get(x,y+1,z)
                if cap is not None and ("iron_bars" in cap or cap==deck):
                    front[(x,z)]=y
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
                    if k in covered:
                        continue
                    if abs(X)>E+dx or abs(Z)>E+dz or h>=cuts.get(k,1000):
                        continue
                    # A suspended deck can have a lower road trench beneath it.
                    if k in floors and k not in dam and not (abs(X)<=29+dx and abs(Z)<B and floors[k]>=8):
                        continue
                    # Narrow vertical retaining walls when RETAINED_TRENCH is painted.
                    if routes.has_paint and step>2 and cf_mode(X,Z,h)=="RETAINED_TRENCH":
                        continue
                    g=eff_cut_t
                    if terrain.has_data and terrain.loaded(X,Z):
                        actual=terrain.solid_y(X,Z)
                        if actual is not None:
                            g=actual
                    if h<g:
                        cuts[k]=h
                        nxt[k]=h
            front=nxt
        # A single excavation interval per column, leaving the native surface at h.
        for k in cuts:
            if k not in dam:
                floors[k]=cuts[k]+1
