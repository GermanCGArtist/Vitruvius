# Use the fence sill as the footprint, never the driving surface.
sills={}
for k in wing:
    x,z=k
    y=floors[k]+1
    backing=geo1.get(x,y-1,z)
    if geo1.get(x,y,z)==deck and (backing==edge or (cf_mixed and (backing==deck or (backing is not None and "cobblestone_stairs" in backing)))):
        block=geo1.get(x,y+1,z)
        if block is not None and ("iron_bars" in block or block==deck):
            sills[k]=y
# Connect the nearest end of each sill to a structural jamb across
# missing verge blocks. Use face neighbours and stay outside gutters.
parents={}
front={}
for k in jambs:
    front[k]=k
    parents[k]=k
links={}
for step in range(7):
    nxt={}
    for x,z in front:
        origin=front[(x,z)]
        for u,v,d in dirs:
            p=(x+u,z+v)
            if p in parents or p in covered or p in under or p in tops:
                continue
            if p in sills:
                if abs(sills[p]-jambs[origin])<=2 and wing[p]<=5:
                    closer=False
                    for a,b in around:
                        t=(p[0]+a,p[1]+b)
                        if t in sills and wing[t]<wing[p]:
                            closer=True
                    if closer:
                        continue
                    q=(x,z)
                    while q!=origin:
                        links[q]=jambs[origin]
                        q=parents[q]
                continue
            if p not in wing and p not in dam and p in floors:
                continue
            if p in floors and p not in dam:
                base=floors[p]+1
                if geo1.get(p[0],base+1,p[1]) not in [None,"minecraft:torch"]:
                    continue
            parents[p]=(x,z)
            nxt[p]=origin
    front=nxt
for k in [] if cf_mixed else links:
    x,z=k
    y=links[k]
    if k in dam:
        dam.pop(k)
    floors[k]=min(y-1,floors.get(k,y-1))
    geo.fill(x,floors[k],z,x,y,z,edge)
    sills[k]=y
    wing[k]=0
# Only grow wings from a face-connected jamb. On elevated roads
# follow the actual low bore edge instead of the remote fence line.
returns={}
def besideRoad(a,b,y):
    for u,v,d in dirs:
        if abs(tops.get((a+2*u,b+2*v),-100)-y)<=1 or abs(tops.get((a+u,b+v),-100)-y)<=1:
            return True
    return False
if cf_mixed:
    sills={}
    front={}
    for k in jambs:
        if k not in deepJambs and geo.get(k[0],jambs[k]+3,k[1]) in [deck,edge]:
            front[k]=jambs[k]
    for i in range(1,12):
        nxt={}
        for x,z in front:
            h=front[(x,z)]
            for u,v,d in dirs:
                q=(x+u,z+v)
                if q in sills or q in covered or q in under or q in tops or q in dam or q not in floors:
                    continue
                a,b=q
                y=floors[q]+1
                if abs(y-h)>1 or not geo1.has(a,y,b):
                    continue
                if not besideRoad(a,b,y):
                    continue
                if geo1.get(a,y+1,b) is not None:
                    continue
                sills[q]=y
                returns[q]=i
                nxt[q]=y
        front=nxt
for k in sills:
    x,z=k
    y=sills[k]
    height=max(3,8-wing.get(k,0)//2)
    if k in links:
        height=8
    material=edge
    if k in returns:
        height=max(2,8-(returns[k]-1)//2)
        material=deck
    geo.fill(x,y+1,z,x,y+height-1,z,material)
    geo.fill(x,y+height-1,z,x,y+height,z,deck)
    geo.set(x,y+height+1,z,"minecraft:smooth_stone_slab[type=bottom]")
    portalCuts[k]=y+height+1
