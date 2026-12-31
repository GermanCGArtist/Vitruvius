sx=SIGNX
sz=SIGNZ
loop=ISLOOP
guide=[]
if loop:
    for i in range(161):
        t=i*math.pi*1.5/160
        guide.append((62+40*math.sin(t),62-40*math.cos(t)))
else:
    for rev in [0,1]:
        for i in range(81):
            t=i/80 if rev==0 else 1-i/80
            k=1-t
            u=28*k*k*k+84*k*k*t+219*k*t*t+106*t*t*t
            v=194*k*k*k+471*k*k*t+423*k*t*t+106*t*t*t
            if rev==0:
                guide.append((u,v))
            else:
                guide.append((v,u))
if curve1 is not None:
    handles.curve("stripe",curve=curve1,parameter="SOCKET",spline_type="catmull_rom",snap=1,label="SOCKET")
    custom=[]
    for x,y,z in curve1.path:
        # Curves use the authored 3/2 frame. Apply lane widening once at emission.
        custom.append((max(22,min(194,sx*x)),max(22,min(194,sz*z-4))))
    if len(custom)>0:
        u,v=guide[0]
        if (custom[0][0]-u)**2+(custom[0][1]-v)**2>(custom[-1][0]-u)**2+(custom[-1][1]-v)**2:
            custom=custom[::-1]
        guide=guide[:9]+custom+guide[-9:]
samples=[]
for i in range(1,len(guide)):
    u,v=guide[i-1]
    U,V=guide[i]
    # Translate the tangent with its fork, blending back into the free bend.
    t=(i-1)/(len(guide)-1)
    T=i/(len(guide)-1)
    if not loop:
        t=1-t
        T=1-T
    u=u+RAMPKEYa94*min(1,max(0,(0.48-t)/0.31))
    U=U+RAMPKEYa94*min(1,max(0,(0.48-T)/0.31))
    v=v+RAMPKEYa99*min(1,max(0,(t-0.52)/0.31))
    V=V+RAMPKEYa99*min(1,max(0,(T-0.52)/0.31))
    u=max(22,min(210,u))
    U=max(22,min(210,U))
    v=max(22,min(210,v))
    V=max(22,min(210,V))
    n=max(1,int(math.ceil(math.sqrt((U-u)**2+(V-v)**2)*1.5)))
    for k in range(n):
        samples.append((u+(U-u)*k/n,v+(V-v)*k/n))
rid="SOCKET"
stations=[]
pts=[]
length=0.0
pixels={}
for i in range(len(samples)):
    u,v=samples[i]
    h=round(10*min(1,max(0,(i/len(samples)-0.125)/0.75))) if loop else 0
    if i>0:
        length+=math.sqrt((u-U)**2+(v-V)**2+(h-H)**2)
    U=u
    V=v
    H=h
    stations.append(length)
    pts.append([sx*(u+dx),h,sz*(v+dz)])
    for x in range(round(u)-4,round(u)+5):
        for z in range(round(v)-4,round(v)+5):
            d=(x-u)**2+(z-v)**2
            key=(x,z)
            if d<=20.25 and d<pixels.get(key,(100,0))[0]:
                pixels[key]=(d,h,i)
routes.declare_route(rid,rid,group="Loops" if loop else "Directs",length=length,points=pts,anchors=[["start",0,"fork"]])
profile=[]
for i in range(len(pts)):
    h=pts[i][1]
    if routes.has_paint:
        st=stations[i]
        fade=min(1,max(0,(min(st,length-st)-36)/16))
        h=round(h+(routes.deck_y(rid,st,h)-h)*fade)
        if i>0:
            h=max(profile[-1]-1,min(profile[-1]+1,h))
    profile.append(h)
for key in pixels:
    u,v=key
    idx=pixels[key][2]
    h=profile[idx]
    if v<=26:
        h=0
    elif u<=26:
        legacy_h=max(0,10-max(0,v-96)*10//62)
        h=legacy_h
    geo.set(sx*(u+dx),h,sz*(v+dz),road)
    if routes.has_paint:
        geo.add_to_group("CF/"+rid+"/"+str(int(round(stations[idx]))),sx*(u+dx),h,sz*(v+dz))
