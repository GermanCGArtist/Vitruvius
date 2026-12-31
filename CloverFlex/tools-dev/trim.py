if viaduct or routes.has_paint:
    stairs={}
    full=False
    reverse={"east":"west","west":"east","north":"south","south":"north"}
    # Trim inside the existing deck envelope. Face the thick half inwards.
    for x,y,z in fences:
        best=0
        inward=""
        for u,v,d in dirs:
            score=0
            for i in [1,2,3,4]:
                a=x+i*u
                b=z+i*v
                if geo1.has(a,y,b) or geo1.has(a,y-1,b):
                    score+=1
                if geo1.get(a,y,b) in [road,paint,"minecraft:gold_block"]:
                    score+=2
            if not geo1.has(x-u,y,z-v) and not geo1.has(x-u,y-1,z-v):
                score+=4
            if score>best:
                best=score
                inward=d
        if inward!="" and geo.get(x,y-1,z)==deck:
            stairs[(x,y-1,z)]=(inward,"top")
    # At diagonal steps two consecutive inverted stairs can face the
    # same way. Their lower quarters then leave a notch in the soffit.
    # Give the outer stair a solid return inside the existing deck.
    backing={}
    for x,y,z in stairs:
        for u,v,d in dirs:
            if stairs[(x,y,z)][0]==d:
                q=(x+u,y,z+v)
                if q in stairs:
                    backing[q]=True
                elif geo.get(x+u,y,z+v) not in [deck,edge]:
                    backing[(x,y,z)]=True
    for x,y,z in backing:
        stairs.pop((x,y,z))
        geo.set(x,y,z,"minecraft:cobblestone")
    # Resolve each row independently against the final neighbouring blocks.
    for x,y,z in fences:
        for dy in [1,2]:
            m=geo.get(x,y+dy,z)
            if m is None or "iron_bars" not in m:
                continue
            sides=[]
            for u,v,d in dirs:
                other=geo.get(x+u,y+dy,z+v)
                if other==deck or (other is not None and "iron_bars" in other):
                    sides.append(d+"=true")
            if len(sides)>0:
                geo.set(x,y+dy,z,"minecraft:iron_bars["+",".join(sides)+"]")
            else:
                geo.set(x,y+dy,z,deck)

