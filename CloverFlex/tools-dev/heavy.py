# Integer X runs, then coalesce identical runs across adjacent Z rows.
# No terrain writes. Regions are linked to the instance transform in SceneOutput.
if draft and (viaduct or cf_mixed):
    geo.clear()
    for x,y,z,m in geo1.blocks():
        if m!="minecraft:emerald_block":
            geo.set(x,y,z,deck if m=="minecraft:diamond_block" else m)
if (earthworks and not viaduct) or (cf_mixed and not draft):
    rows={}
    floors={}
    tops={}
    for x,y,z,m in geo1.blocks():
        col=(x,z)
        if m!="minecraft:torch":
            floors[col]=min(floors.get(col,y),y)
        if m==road or m==paint:
            tops[col]=max(tops.get(col,y),y)
    # Before final material grouping only the actual bank skin carries this tag.
    dam={}
    for x,y,z in geo1.group("Earthworks/dirt"):
        dam[(x,z)]=y
    # TUNNELS
    cuts={}
    # PORTAL_WINGS
    # TRENCH
    # The lower road needs continuous open bays, including between H-frame legs.
    for x in range(-29-dx,30+dx):
        for sign in [-1,1]:
            for a in range(30+dz,B-7):
                k=(x,sign*a)
                if k not in covered and not under and not cf_mixed:
                    floors[k]=min(1,floors.get(k,1))
    # Flare the exposed end faces into the adjoining trench, one step per block.
    if trench and not full and not under and not cf_mixed:
        for sx in [-1,1]:
            for sz in [-1,1]:
                for i in range(1,9):
                    for a in range(30+dz,B):
                        k=(sx*(29+dx+i),sz*a)
                        h=i+max(0,a-B+8)
                        if k in covered:
                            continue
                        if k in dam:
                            cuts[k]=min(cuts.get(k,1000),h)
                        elif k not in floors or k in cuts:
                            floors[k]=min(floors.get(k,1000),h+1)
    for col in [] if full else floors:
        x,z=col
        if covered.get(col,0)==-100:
            continue
        bottom=floors[col]
        if cf_mixed and col not in covered and col not in cuts and col not in portalCuts:
            if cf_mode(x,z,tops.get(col,bottom+1)) in ["BRIDGE","EMBANKMENT","AT_GRADE"]:
                continue
        if col in dam and col not in covered:
            # A buried batter is not a wall. Remove only native terrain above
            # the higher of the bank skin and the incoming road cut.
            if abs(z)<B and abs(x)<=29+dx:
                bottom=dam[col]
            elif col in cuts:
                bottom=max(dam[col],cuts[col]+1)
            else:
                continue
        ground=routes.fallback_y(cutheight)
        if terrain.has_data and terrain.loaded(x,z):
            actual=terrain.surface_y(x,z)
            if actual is not None:
                ground=actual
        # Dig through the bank and verge footprint. No blanket cuts in loop interiors.
        if col in covered:
            ground=covered[col]
        if col in portalCuts:
            ground=max(ground,portalCuts[col])
        top=tops.get(col,ground)
        if bottom<=min(top,ground):
            key=("DIG",bottom,min(top,ground),z)
            if key not in rows:
                rows[key]=[]
            rows[key].append(x)
        if col in tops and (col not in covered or ground>top):
            key=("CLEAR",top+1,ground if col in covered else max(top+clearance,ground),z)
            if key not in rows:
                rows[key]=[]
            rows[key].append(x)
    spans={}
    for key in sorted(rows):
        role,lo,hi,z=key
        xs=sorted(rows[key])
        start=xs[0]
        last=start
        for x in xs+[xs[-1]+2]:
            if x>last+1:
                k=(role,lo,hi,start,last)
                if k in spans:
                    first,end=spans[k]
                    if end+1==z:
                        spans[k]=(first,z)
                    else:
                        geo.role_box(start,lo,first,last,hi,end,role,"Earthworks/"+role)
                        spans[k]=(z,z)
                else:
                    spans[k]=(z,z)
                start=x
            last=x
    for k in spans:
        role,lo,hi,start,last=k
        first,end=spans[k]
        geo.role_box(start,lo,first,last,hi,end,role,"Earthworks/"+role)

