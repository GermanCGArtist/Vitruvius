# Bundesstrasse low and deep cross sections, widened to the finished pavement.
# Respects painted structure_mode per route station and world-space fallback surface Y.
covered={}
under={}
portalCuts={}
apron={}
wing={}
jambs={}
deepJambs={}
full=False
eff_cut=routes.fallback_y(cutheight)
has_paint=routes.has_paint
if not draft and (terrain.has_data or eff_cut>=tunneldepth or has_paint):
    w=29+dx
    r=29+dz
    grades={}
    deep={}
    forced_open=False
    for k in floors:
        x,z=k
        if k in dam and not (abs(x)<=w and abs(z)<B):
            continue
        h=10 if abs(x)<=w and abs(z)<=B else tops.get(k,floors[k]+1)
        g=eff_cut
        if terrain.has_data and terrain.loaded(x,z):
            actual=terrain.solid_y(x,z)
            if actual is not None:
                g=actual
        pm=cf_mode(x,z,h) if has_paint else "AUTO"
        if pm in ["AT_GRADE","EMBANKMENT","BRIDGE","OPEN_CUTTING","RETAINED_TRENCH"]:
            forced_open=True
            continue
        if pm=="LOW_TUNNEL":
            grades[k]=h
            deep[k]=False
        elif pm=="DEEP_TUNNEL":
            grades[k]=h
            deep[k]=True
        # Give the first ramp lift a cut-and-cover throat when the
        # lower motorway is buried. Keep the mouth clear of the shared fork.
        elif h==1 and abs(x)>w and abs(z)>=r and g>=tunneldepth and g-h<tunneldepth:
            grades[k]=h
            deep[k]=False
        elif g-h>=tunneldepth:
            grades[k]=h
            deep[k]=g-h>=deepdepth
    # Resolve cover separately at the two stacked road surfaces.
    # An open upper carriageway may run over a completely enclosed lower one.
    for x in range(-w,w+1):
        for z in range(-r,r+1):
            k=(x,z)
            ground=eff_cut
            if terrain.has_data and terrain.loaded(x,z):
                actual=terrain.solid_y(x,z)
                if actual is not None:
                    ground=actual
            pm=cf_mode(x,z,0) if has_paint else "AUTO"
            if pm in ["LOW_TUNNEL","DEEP_TUNNEL"] or (pm=="AUTO" and ground>=tunneldepth):
                under[k]=pm=="DEEP_TUNNEL" or (pm=="AUTO" and ground>=deepdepth)
    for k in under:
        if tops.get(k,10)<9:
            tops.pop(k)
    full=not forced_open
    for key in floors:
        if key not in grades and key not in dam:
            full=False
            break
    if len(grades)>0 or len(under)>0:
        buried_crossing=len(under)==(2*w+1)*(2*r+1)
        if buried_crossing and not full:
            for x in range(-w,w+1):
                for z in range(1-B,B):
                    if (x,z) not in grades:
                        floors[(x,z)]=9
                        if (x,z) in dam:
                            dam.pop((x,z))
        # Keep the original open-air asset only outside the roof footprint.
        geo.clear()
        for x,y,z,m in geo1.blocks():
            if cf_mixed and (x,z) in grades and abs(x)<=w and abs(z)<=r and (x,z) not in under and y<8:
                geo.set(x,y,z,m)
                continue
            if (x,z) not in grades and (x,z) in under and y<9:
                continue
            if buried_crossing and abs(x)<=w and abs(z)<B and y<9:
                continue
            if (x,z) not in grades and ((x,z) not in dam or not full):
                if buried_crossing and abs(x)<=w and abs(z)<B:
                    if y==9:
                        m=edge
                    elif y==10 and m==deck and abs(x)<w:
                        m=dirt
                geo.set(x,y,z,m)
        slab="minecraft:smooth_stone_slab[type=top]"
        reverse={"east":"west","west":"east","north":"south","south":"north"}
        # Duplicate the collector median instead of taking width out of lanes.
        # The two extra stations on each approach keep every existing curve sample.
        source={}
        if full:
            expanded={}
            for x,z in grades:
                sx=1 if x>0 else -1
                sz=1 if z>0 else -1
                for a in range(3) if abs(x)==17+dx else [2 if abs(x)>17+dx else 0]:
                    for b in range(3) if abs(z)==17+dz else [2 if abs(z)>17+dz else 0]:
                        p=(x+a*sx,z+b*sz)
                        source[p]=(x,z)
                        expanded[p]=grades[(x,z)]
            grades=expanded
            w=w+2
            r=r+2
        stairs={}
        for bottompass in [False,True]:
            cells={}
            lanes={}
            gutters={}
            shoulders={}
            walls={}
            modes=under if bottompass and not full else deep
            for k in under if bottompass and not full else grades:
                x,z=k
                if bottompass and (abs(x)>w or abs(z)>r):
                    continue
                h=0 if bottompass else grades[k]
                cells[k]=h
                X,Z=source.get(k,k)
                m=geo1.get(X,h,Z)
                if m==road or m==paint:
                    lanes[k]=m
                if not bottompass:
                    covered[k]=-100
            # Infer the high side from all adjoining pavement, including bends.
            for k in cells:
                if k in lanes:
                    continue
                x,z=k
                h=cells[k]
                candidates=[]
                for u,v,d in dirs:
                    p=(x-u,z-v)
                    if p in lanes and abs(cells[p]-h)<=1:
                        candidates.append(d)
                if len(candidates)>0:
                    gutters[k]=candidates[0]
            for k in cells:
                if k in lanes or k in gutters:
                    continue
                x,z=k
                for u,v,d in dirs:
                    p=(x-u,z-v)
                    if p in gutters and abs(cells[p]-cells[k])<=1:
                        shoulders[k]=d
                        break
            for k in cells:
                if k in lanes or k in gutters or k in shoulders:
                    continue
                x,z=k
                for u,v in around:
                    p=(x+u,z+v)
                    if (p in shoulders or p in gutters) and abs(cells[p]-cells[k])<=1:
                        walls[k]=True
                        break
            # Partial tunnels retain the original three-wide median at collectors.
            if not full:
                for k in list(shoulders):
                    x,z=k
                    if ((x-1,z) in gutters and (x+1,z) in gutters) or ((x,z-1) in gutters and (x,z+1) in gutters):
                        shoulders.pop(k)
                        walls[k]=True
            # Keep only walls joined to a longer run. A taper can leave
            # two or three cells between gutters without a supporting wall.
            visited={}
            for seed in list(walls):
                if seed in visited:
                    continue
                run=[seed]
                visited[seed]=True
                idx=0
                while idx<len(run):
                    x,z=run[idx]
                    idx=idx+1
                    for u,v,d in dirs:
                        p=(x+u,z+v)
                        if p in walls and p not in visited and abs(cells[p]-cells[(x,z)])<=1:
                            run.append(p)
                            visited[p]=True
                if len(run)<5:
                    for p in run:
                        walls.pop(p)
                        shoulders[p]="north"
            # PORTAL_FIELD
            # Close narrow median slots between paired portal jambs.
            for k in mouth:
                if mouth[k]<=4 and k not in lanes and k not in gutters and k not in shoulders:
                    x,z=k
                    if ((x-1,z) in walls and (x+1,z) in walls) or ((x,z-1) in walls and (x,z+1) in walls):
                        walls[k]=True
            # Cover narrow, unused slivers between adjacent linings.
            if cf_mixed:
                for k in cells:
                    if k in lanes or k in walls or k in gutters or k in shoulders:
                        continue
                    x,z=k
                    for u,v in [(1,0),(0,1)]:
                        if (x-u,z-v) in walls and (x+u,z+v) in walls:
                            walls[k]=True
            # Measure from the lining, never the roadside markings. Where a
            # wall stops the soffit rises smoothly into the shared chamber.
            bands={}
            faces={}
            front=walls
            for n in range(1,6):
                nxt={}
                for X,Z in front:
                    for u,v,d in dirs:
                        p=(X-u,Z-v)
                        if p in cells and p not in walls and p not in bands and abs(cells[p]-cells[(X,Z)])<=1:
                            if p in lanes or p in gutters or p in shoulders:
                                bands[p]=n
                                faces[p]=d
                                nxt[p]=True
                front=nxt
            # Bridge diagonal pairs on the chamber side. At a wall nose
            # this forms a continuous U instead of an isolated tip block.
            for tier in [1,2,5]:
                elbows={}
                for x,z in cells:
                    k=(x,z)
                    if k in walls or (tier==1 and k in lanes):
                        continue
                    if bands.get(k,6)!=tier+1 and not (tier==2 and bands.get(k,6)==4):
                        continue
                    if k not in lanes and k not in shoulders and k not in gutters:
                        continue
                    adjacent=[]
                    for u,v,d in dirs:
                        p=(x+u,z+v)
                        if bands.get(p,0)==tier and cells[p]==cells[k]:
                            adjacent.append((d,faces[p]))
                    if len(adjacent)==2 and adjacent[0][0]!=reverse[adjacent[1][0]]:
                        a,b=adjacent[0]
                        c,f=adjacent[1]
                        if b==c or f==a:
                            elbows[k]=a if b==c else c
                for k in elbows:
                    bands[k]=tier
                    faces[k]=elbows[k]
                    if tier==1:
                        x,z=k
                        for u,v,d in dirs:
                            p=(x-u,z-v)
                            if bands.get(p,0)==3 and cells[p]==cells[k]:
                                bands[p]=2
                                faces[p]=d
            daylight={}
            # Monotone underside in half blocks. No full block projects
            # below the thin edge of a stair. Keep the highest tier flat.
            opening={}
            for k in cells:
                if k in lanes or k in gutters or k in shoulders:
                    rise=6
                    if modes[source.get(k,k)]:
                        n=bands.get(k,6)
                        # A single spring line avoids a shelf at the collar seam.
                        rise=4 if n==1 else 5 if n==2 else 6 if n<=4 else 7
                        if k in lanes:
                            rise=max(6,rise)
                    opening[k]=cells[k]+rise
            for k in cells:
                x,z=k
                h=cells[k]
                if k not in opening and k not in walls:
                    # Step back native ground on the unused strip beside a jamb.
                    if k in mouth and k not in under and mouth[k]<=12:
                        apron[k]=h+min(8,1+mouth[k]//2)
                    continue
                isdeep=modes[source.get(k,k)]
                roof=h+7
                if isdeep:
                    roof=h+(5 if k in walls else 8 if bands.get(k,6)>=4 else 7)
                    if k in opening:
                        roof=opening[k]+1
                    for u,v in around:
                        p=(x+u,z+v)
                        if p in opening and abs(cells[p]-h)<=2:
                            roof=max(roof,opening[p]+1)
                if k in walls:
                    geo.fill(x,h,z,x,roof,z,deck if isdeep else edge)
                else:
                    if k in gutters:
                        stairs[(x,h,z)]=(gutters[k],"bottom")
                    else:
                        geo.set(x,h,z,lanes.get(k,deck))
                    if isdeep:
                        spring=opening[k]
                        n=bands.get(k,6)
                        # Keep a full backing above every half-block. At bends
                        # only place a stair with a real neighbour on its thick side.
                        aligned=False
                        if n in [1,2,5]:
                            for u,v,d in dirs:
                                if d==faces[k]:
                                    p=(x+u,z+v)
                                    aligned=p in walls or (p in opening and opening[p]<spring)
                        if aligned:
                            stairs[(x,spring,z)]=(faces[k],"top")
                        else:
                            geo.set(x,spring,z,slab)
                        geo.fill(x,spring+1,z,x,roof,z,deck)
                    else:
                        geo.set(x,roof,z,deck)
                        if k in shoulders:
                            geo.set(x,h+6,z,slab)
                # PORTAL_FACE
                # Native rock supports the deep floor. Retain the backing
                # beneath gravity-affected white concrete powder.
                base=h
                if not full or not isdeep or lanes.get(k)==paint:
                    base=h-1
                    geo.set(x,base,z,edge)
                if not bottompass or full:
                    covered[k]=max(covered[k],roof)
                if full or bottompass:
                    # Independent bores leave natural rock between the decks.
                    for role,lo,hi in [("DIG",base,h),("CLEAR",h+1,roof)]:
                        key=(role,lo,hi,z)
                        if key not in rows:
                            rows[key]=[]
                        rows[key].append(x)

                else:
                    floors[k]=h-1
            # A bend can quantise one station back across the rim. Seal
            # enclosed notches with the same soffit and backing as the bore.
            if not bottompass:
                for k in daylight:
                    x,z=k
                    h=cells[k]
                    if k not in lanes and k not in gutters and k not in shoulders:
                        continue
                    sides=0
                    for u,v,d in dirs:
                        p=(x+u,z+v)
                        if p in opening and p not in daylight and abs(cells[p]-h)<=1:
                            sides=sides+1
                    if sides>=3:
                        spring=opening[k]
                        geo.set(x,spring,z,slab)
                        geo.fill(x,spring+1,z,x,spring+2,z,deck)
                        covered[k]=spring+2
                        apron[k]=spring+2
            # Standing torches on paint. Flood along the actual road surface,
            # then fill isolated shadows at broad merges from the road itself.
            light={}
            front={}
            for k in lanes:
                x,z=k
                if lanes[k]==paint and (x%9==0 or z%9==0):
                    for u,v,d in dirs:
                        if (x+u,z+v) in gutters and (x*v+z*u)%9==0:
                            front[k]=True
                            break
            for k in front:
                x,z=k
                geo.set(x,cells[k]+1,z,"minecraft:torch")
                light[k]=14
            for step in range(13):
                nxt={}
                for x,z in front:
                    for u,v,d in dirs:
                        p=(x+u,z+v)
                        if p in lanes or p in shoulders or p in gutters:
                            value=light[(x,z)]-1-abs(cells[(x,z)]-cells[p])
                            if value>light.get(p,0):
                                light[p]=value
                                nxt[p]=True
                front=nxt
            for candidates in [lanes,shoulders]:
                for k in sorted(candidates):
                    if k in light:
                        continue
                    x,z=k
                    if k in shoulders:
                        for u,v in around:
                            q=(x+u,z+v)
                            if q in lanes and abs(cells[q]-cells[k])<=1:
                                k=q
                                x,z=q
                                break
                    geo.set(x,cells[k]+1,z,"minecraft:torch")
                    light[k]=14
                    front={k:True}
                    for step in range(13):
                        nxt={}
                        for X,Z in front:
                            for u,v,d in dirs:
                                p=(X+u,Z+v)
                                if p in lanes or p in shoulders or p in gutters:
                                    value=light[(X,Z)]-1-abs(cells[(X,Z)]-cells[p])
                                    if value>light.get(p,0):
                                        light[p]=value
                                        nxt[p]=True
                        front=nxt

        # Resolve vanilla stair shapes after both levels have been placed.
        # Front perpendicular stair -> outer, rear -> inner, subject to
        # the parallel-neighbor guard on the opposite side of the turn.
        left={"east":"north","north":"west","west":"south","south":"east"}
        vector={"east":(1,0),"west":(-1,0),"north":(0,-1),"south":(0,1)}
        if not full:
            # Include adjoining outdoor gutters in the same vanilla neighbour pass.
            for x,y,z,m in geo.blocks():
                if "stone_brick_stairs[" in m and (x,y,z) not in stairs:
                    stairs[(x,y,z)]=(m.split("facing=")[1].split(",")[0],"bottom")
        for x,y,z in stairs:
            d,half=stairs[(x,y,z)]
            u,v=vector[d]
            shape="straight"
            for sign in [1,-1]:
                other=stairs.get((x+sign*u,y,z+sign*v))
                if other is None or other[1]!=half:
                    continue
                turn=other[0]
                if turn==d or turn==reverse[d]:
                    continue
                a,b=vector[turn]
                if stairs.get((x-sign*a,y,z-sign*b))==(d,half):
                    continue
                shape=("outer_" if sign==1 else "inner_")+("left" if turn==left[d] else "right")
                break
            material="stone_brick_stairs" if half=="bottom" else "cobblestone_stairs"
            geo.set(x,y,z,"minecraft:"+material+"[facing="+d+",half="+half+",shape="+shape+"]")
