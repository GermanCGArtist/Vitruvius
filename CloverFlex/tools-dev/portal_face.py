# Bundesstrasse low 01/02: recessed stair soffit, projecting stone
# headband and slab coping. The deep variant keeps the arched opening.
if k in mouth and k not in under and not (abs(x)<=w and abs(z)<B):
    distance=mouth[k]
    # A skewed ramp needs extra return length to enclose the diagonal
    # steps of the opening. The straight headwall only needs two courses.
    skew=abs(x)>w and abs(z)>r
    if isdeep:
        # Cross the carriageway with a single crown. Only the jambs and
        # haunches project beyond this plane, never isolated roof strips.
        if cf_mixed:
            route,station,kind=cf_pick(x,z,h)
            if kind=="DEEP_TUNNEL":
                for delta in range(1,18):
                    before=cf_stations.get((route,station-delta),kind)
                    after=cf_stations.get((route,station+delta),kind)
                    if before not in ["LOW_TUNNEL","DEEP_TUNNEL"] or after not in ["LOW_TUNNEL","DEEP_TUNNEL"]:
                        distance=delta-1
                        break
        band=0 if k in walls else bands.get(k,6)
        onset=0 if band==0 else 7 if band==1 and k not in lanes else 10 if band==2 and k not in lanes else 12
        if distance<onset:
            # Leave the approach clear all the way to daylight.
            for yy in range(h+1,roof+1):
                if (x,yy,z) in stairs:
                    stairs.pop((x,yy,z))
                geo.remove(x,yy,z)
            roof=h
            daylight[k]=True
        elif distance<=14:
            cap=h+min(8,1+distance//2)
            if k not in walls:
                cap=max(cap,opening[k]+1)
            for yy in range(cap+1,roof+1):
                geo.remove(x,yy,z)
            if cap>roof:
                geo.fill(x,roof+1,z,x,cap,z,deck)
            roof=cap
            if distance%2==1 and distance<12:
                geo.set(x,roof+1,z,"minecraft:smooth_stone_slab[type=bottom]")
                roof=roof+1
    elif distance<=(3 if skew else 1):
        if k in walls:
            geo.fill(x,h+1,z,x,roof,z,deck)
            if distance>0:
                geo.fill(x,h+1,z,x,h+3,z,edge)
        else:
            n=bands.get(k,6)
            if n==1:
                stairs[(x,h+6,z)]=(faces[k],"top")
            elif n<=3:
                geo.set(x,h+6,z,slab)
        cap=h+8
        if cap>roof:
            geo.fill(x,roof+1,z,x,cap,z,deck)
        roof=max(roof,cap)
        if distance==0:
            geo.set(x,roof+1,z,"minecraft:smooth_stone_slab[type=bottom]")
            roof=roof+1
    # The upper dig must start immediately above the final masonry.
    # Otherwise a native sandstone layer remains suspended in the opening.
    if distance<=(14 if isdeep else 2):
        apron[k]=roof
