# Generate viaducts from the actual finished footprint, before barriers.
footprint={}
paving={}
# The axis carries the median along its edited alignment. Drop only
# that surface and its own backing so the crossing road survives.
geo.clear()
for x,y,z,m in geo1.blocks():
    if m=="minecraft:emerald_block" or geo1.get(x,y+1,z)=="minecraft:emerald_block":
        continue
    geo.set(x,y,z,m)
    if m==dirt and (not cf_mixed or cf_mode(x,z,y)=='BRIDGE'):
        geo.set(x,y,z,deck)
    if m==road or m==paint:
        paving[(x,z)]=min(y,paving.get((x,z),y))
    if m==edge or m==deck:
        if geo1.has(x,y+1,z):
            if not cf_mixed or cf_mode(x,z,y+1)=="BRIDGE":
                geo.set(x,y,z,deck)
            footprint[(x,z)]=min(y,footprint.get((x,z),y))
    if m=="minecraft:diamond_block":
        geo.set(x,y-1,z,deck if not cf_mixed or cf_mode(x,z,y)=='BRIDGE' else edge)
        # Carry the median station through to the post pass, even on bends.
        for u,v,d in dirs:
            if geo1.get(x+u,y,z+v)=="minecraft:emerald_block":
                station=z if u!=0 else x
                # A diagonal step can see the centre on two sides. Use the
                # road axis, not the last neighbour, to choose the station.
                if abs(x)>E-70 or abs(z)>E-70:
                    station=x if abs(x)>abs(z) else z
                geo.set(x,y,z,"minecraft:lapis_block" if station%8==0 else "minecraft:lapis_ore")
                break

# Mainline frames follow deck cross sections. Centre the supports on
# separate carriageways and skip stations where a ramp has peeled away.
frames=[]
for vertical in [False,True]:
    extra=dx if vertical else dz
    extent=E+(dz if vertical else dx)
    for station in range(-extent,extent+1):
        crossing=vertical and (station==0 or abs(station)==31+dz)
        if vertical and not crossing and abs(station)<31+dz+pierspan//2:
            continue
        if not crossing and station%pierspan!=0 and abs(station)!=extent-3:
            continue
        if abs(station)>extent-3 and abs(station)!=extent-3:
            continue
        if abs(station)!=extent-3 and extent-3-abs(station)<pierspan//2:
            continue
        if vertical and station!=0 and abs(station)<=29+dz:
            continue
        for sign in [-1,1]:
            for offset in [(8 if crossing else 9)+extra//2,22+extra]:
                x=sign*offset if vertical else station
                z=station if vertical else sign*offset
                if (x,z) in footprint:
                    frames.append((x,z,1 if vertical else 0,0 if vertical else 1,4))
# Use points inside the road strip for curved spans. A spatial exclusion
# grid keeps adjacent frames apart independent of the curve heading.
near={}
for x,z,u,v,radius in frames:
    near[(x,z)]=1
gap=max(10,pierspan-3)
for x,z in sorted(paving):
    if abs(x)<=29+dx or abs(z)<=29+dz or (x+z)%2:
        continue
    if cf_mixed and cf_mode(x,z,paving[(x,z)])!="BRIDGE":
        continue
    countx=0
    countz=0
    for i in range(-5,6):
        if (x+i,z) in paving:
            countx+=1
        if (x,z+i) in paving:
            countz+=1
    u=1 if countx<=countz else 0
    v=1-u
    if (x-3*u,z-3*v) not in paving or (x+3*u,z+3*v) not in paving:
        continue
    if (x,z) in near:
        continue
    frames.append((x,z,u,v,2))
    for i in range(-gap,gap+1):
        for j in range(-gap,gap+1):
            if i*i+j*j<gap*gap:
                near[(x+i,z+j)]=1
for x,z,u,v,radius in frames:
    h=footprint.get((x,z),-1)
    if cf_mixed and cf_mode(x,z,h+1)!="BRIDGE":
        continue
    valid=True
    for i in range(-radius-1,radius+2):
        for j in [-1,0,1]:
            a=x+i*u+j*v
            b=z+i*v+j*u
            if (a,b) not in footprint or abs(footprint[(a,b)]-h)>1:
                valid=False
            h=min(h,footprint.get((a,b),h))
    if not valid:
        continue
    for i in range(-radius-1,radius+2):
        for j in [-1,0,1]:
            a=x+i*u+j*v
            b=z+i*v+j*u
            geo.fill(a,h-1,b,a,footprint[(a,b)],b,deck)
            if abs(abs(i)-radius)<=1:
                base=routes.fallback_y(-pierdepth)
                if terrain.has_data and terrain.loaded(a,b):
                    actual=terrain.solid_y(a,b)
                    if actual is not None:
                        base=actual
                if base<h-1:
                    geo.fill(a,base,b,a,base+1,b,edge)
                    # Through the median the shaft stays one block clear of
                    # both fences. Only the footing and header span its width.
                    middle=v==0 and z==0
                    if (j==0 or (not middle and abs(i)==radius)) and base+2<h-1:
                        geo.fill(a,base+2,b,a,h-2,b,deck)
