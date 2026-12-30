# Grow a one-to-one shell from elevated verges only.
# Supports painted BRIDGE replacing EMBANKMENT locally, and lakebed/fixed-world-Y base extension.
occupied={}
seeds={}
w=29+dx
painted_bridge={}
has_paint=routes.has_paint
for x,y,z,m in geo1.blocks():
    if not (abs(x)<=w and abs(z)<B and y>=8):
        occupied[(x,z)]=1
        if m=="minecraft:diamond_block" and y>0:
            if has_paint and cf_mode(x,z,y)=="BRIDGE":
                painted_bridge[(x,z)]=y
            else:
                seeds[(x,z)]=y
for x in range(-w,w+1):
    for s in [-1,1]:
        seeds[(x,s*B)]=8
        geo.set(x,8,s*B,deck)
        geo.set(x,8,s*(B-1),deck)
# Track dynamic base Y per column for embankment extension (hollow shell + stone_brick backing).
emb_base_y=0
if has_paint:
    use_slope=routes.embankment_slope("A99.NB",0.0)
else:
    use_slope=1.0
for h in range(10,0,-1):
    newrow={}
    for key in seeds:
        if seeds[key]==h:
            x,z=key
            for u,v in around:
                k=(x+u,z+v)
                if k not in occupied and k not in seeds and k not in painted_bridge:
                    if abs(x+u)<=w and abs(z+v)<B and h-1>abs(z+v)-B+8:
                        continue
                    if has_paint and cf_mode(x+u,z+v,h-1)=="BRIDGE":
                        painted_bridge[k]=h-1
                        continue
                    newrow[k]=h-1
    for k in newrow:
        seeds[k]=h-1
        x,z=k
        geo.set(x,h-1,z,dirt)
        geo.set(x,h-2,z,edge)
        geo.add_to_group("Earthworks/dirt",x,h-1,z)
# Extend painted EMBANKMENT toes down to solid terrain/lakebed (hollow shell with stone-brick backing).
if has_paint:
    for (x,z),hy in list(seeds.items()):
        if hy==1 and (abs(x)>w or abs(z)>=B):
            solid=terrain.solid_y(x,z) if (terrain.has_data and terrain.loaded(x,z)) else None
            rid,st=cf_route_for(x,z,hy)
            base_info=routes.embankment_base(rid,st,hy,solid)
            base_y=base_info[0]
            unresolved=base_info[1]
            if unresolved:
                validation.warning("embankment_base","Embankment base unresolved at ("+str(x)+","+str(z)+")",suggestion="Recapture lakebed terrain, switch to Bridge, or set Fixed World Y")
            if base_y<0:
                step=max(1,int(round(use_slope)))
                for d in range(1,hy-base_y+1):
                    ny=hy-d
                    nx=x+(step*d if x>0 else (-step*d if x<0 else 0))
                    nz=z
                    if abs(nx)>E+dx or abs(nz)>E+dz or (nx,nz) in occupied:
                        break
                    geo.set(nx,ny,nz,dirt)
                    geo.set(nx,ny-1,nz,edge)
                    geo.add_to_group("Earthworks/dirt",nx,ny,nz)
for z in range(1-B,B):
    for s in [-1,1]:
        geo.set(s,8,z,deck)
        geo.set(s*(w-1),8,z,deck)
        m="east" if s<0 else "west"
        if abs(z)!=B-1:
            geo.set(s*w,8,z,"minecraft:cobblestone_stairs[facing="+m+",half=top,shape=straight]")
for z in [-31-dz,0,31+dz]:
    for s in [-1,1]:
        for c in [8+dx//2,22+dx]:
            for i in range(-5,6):
                x=s*(c+i)
                geo.fill(x,8,z-1,x,8,z+1,deck)
                if abs(i)>=3:
                    pier_base=1
                    if has_paint and terrain.has_data and terrain.loaded(x,z):
                        sy=terrain.solid_y(x,z)
                        if sy is not None and sy<1:
                            pier_base=sy
                    geo.fill(x,pier_base,z-1,x,1,z+1,edge)
                    if z!=0:
                        geo.fill(x,min(-1,pier_base),z-1,x,0,z+1,edge)
                    for j in [-1,0,1]:
                        if abs(i)==4 or j==0:
                            geo.fill(x,2,z+j,x,7,z+j,deck)
# Painted bridge supports along approach spans where dam was replaced by BRIDGE.
if has_paint and len(painted_bridge)>0:
    placed_piers={}
    for (x,z),hy in sorted(painted_bridge.items()):
        if hy>=8:
            geo.set(x,hy-1,z,deck)
            if (x%24==0 or z%24==0) and (x//24,z//24) not in placed_piers:
                placed_piers[(x//24,z//24)]=True
                sy=terrain.solid_y(x,z) if (terrain.has_data and terrain.loaded(x,z)) else 0
                if sy is None:
                    sy=0
                if sy<hy-1 and not (abs(x)<=26+dx and abs(z)<=26+dz):
                    geo.fill(x,sy,z,x,hy-2,z,deck)
                    geo.set(x,sy,z,edge)
