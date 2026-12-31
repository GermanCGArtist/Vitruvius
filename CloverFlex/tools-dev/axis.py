vertical=VERTICAL
extra=dx if vertical else dz
longer=dz if vertical else dx
offset={}
if curve1 is not None:
    handles.curve("axis",curve=curve1,parameter="SOCKET",spline_type="catmull_rom",snap=1,label="SOCKET")
    path=curve1.path
    for n in range(1,len(path)):
        x,y,z=path[n-1]
        X,Y,Z=path[n]
        if vertical:
            x,z=z,x
            X,Z=Z,X
        if X<x:
            x,X,z,Z=X,x,Z,z
        for k in range(max(-E-longer,int(x)),min(E+longer,int(X))+1):
            offset[k]=z+(Z-z)*(k-x)/max(1,X-x)
shifts={}
for sign in [-1,1]:
    prev=0
    for dist in range(0,E+longer+1):
        if dist==0 and sign<0:
            continue
        i=sign*dist
        a=max(0,dist-longer)
        # Keep central crossing and collectors fixed. Ease into the approach.
        lateral=round(min(1,max(0,(a-208)/35))*offset.get(i,0))
        side=max(prev-1,min(prev+1,max(-42,min(42,lateral))))
        old=prev
        prev=side
        shifts[i]=(side,old)
for direction in [-1,1]:
    rid=("A99.NB" if direction>0 else "A99.SB") if vertical else ("A94.EB" if direction>0 else "A94.WB")
    paired=("A99.SB" if direction>0 else "A99.NB") if vertical else ("A94.WB" if direction>0 else "A94.EB")
    pts=[]
    length=0.0
    profile={}
    for i in range(-E-longer,E+longer+1):
        a=max(0,abs(i)-longer)
        side,old=shifts[i]
        h=max(0,10-max(0,a-96)*10//62) if vertical else 0
        if routes.has_paint and not routes.elevation_param("use_legacy",1):
            h=int(routes.solve_axis_y(vertical,a,E,1 if i>=0 else -1))
        if len(pts)>0:
            length+=math.sqrt(1+(side-lastSide)**2+(h-lastH)**2)
        lastH=h
        lastSide=side
        pts.append([side+12*direction,h,i] if vertical else [i,h,side+12*direction])
        profile[i]=(h,length)
    routes.declare_route(rid,rid,group="A99" if vertical else "A94",paired=paired,length=length,points=pts,anchors=[["start",0,"end"]])
    heights={}
    for i in profile:
        h,st=profile[i]
        if routes.has_paint:
            target=int(round(routes.deck_y(rid,st,h)))
            # Preserve the shared crossing and merge elevations.
            a=abs(i)-longer
            fade=min(1,max(0,(a-100)/16),max(0,(abs(a-190)-29)/16))
            h=round(h+(target-h)*fade)
            if i-1 in heights:
                h=max(heights[i-1]-1,min(heights[i-1]+1,h))
        heights[i]=h
    for i in range(E+longer-1,-E-longer-1,-1):
        if routes.has_paint:
            heights[i]=max(heights[i+1]-1,min(heights[i+1]+1,heights[i]))
    for i in profile:
        h=heights[i]
        st=profile[i][1]
        tag="CF/"+rid+"/"+str(int(round(st)))
        pm=cf_resolve(rid,st) if routes.has_paint else "AUTO"
        split=pm=="BRIDGE" or (viaduct and pm=="AUTO")
        side,old=shifts[i]
        sign=1 if i>=0 else -1
        a=max(0,abs(i)-longer)
        station=a
        if vertical:
            neg=OFFSETNW if sign<0 else OFFSETSW
            pos=OFFSETNE if sign<0 else OFFSETSE
        else:
            neg=OFFSETNW if sign<0 else OFFSETNE
            pos=OFFSETSW if sign<0 else OFFSETSE
        if True:
            delta=neg if direction<0 else pos
            a=station-delta
            if station>=236+delta:
                a=236+round((station-236-delta)*38/(38-delta))
            t=min(1,max(0,(a-196)/32))
            shift=round(6*t*t*(3-2*t))
            drop=min(6,max(0,(a-220)//4))
            width=26 if a<187 else 32-shift-drop-round(4*min(1,max(0,(a-249)/18)))
            for j in range(-width-extra,0) if direction<0 else range(width+extra+1):
                q=abs(j)
                r=q-extra
                m=road
                if q<3 or (r==17 and a<196):
                    m=dirt
                elif q==3 or (r>=16 and r<=18 and a==196) or (r in [16,18] and a<197):
                    m=edge
                elif q==4 or (q>4 and r<12 and q%4==0 and i%8<4):
                    m=paint
                elif r==12 and (a<227 or a>=271 or a%8<4):
                    m=paint
                elif r==19-shift and a<219:
                    m=paint
                elif 219<=a and a<227 and r==14-(a-219)//4:
                    m=paint
                elif 190<=a and a<236 and r==25-shift-drop and a%8<4:
                    m=paint
                elif 263<=a and a<272 and r==15-(a-263)//3:
                    m=paint
                if (q==width+extra and a>=273) or (side!=old and (j==3+old-side or j==-3+old-side)):
                    m=edge
                if split and q<3:
                    m="minecraft:emerald_block" if q<2 else "minecraft:diamond_block"
                if vertical:
                    geo.set(j+side,h,i,m)
                else:
                    geo.set(i,h,j+side,m)
                if routes.has_paint:
                    if vertical:
                        geo.add_to_group(tag,j+side,h,i)
                    else:
                        geo.add_to_group(tag,i,h,j+side)
