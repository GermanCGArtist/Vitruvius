rid="SOCKET"
elevated=RAISED
guide=GUIDE
path=guide
if curve1 is not None:
    handles.curve("stripe",curve=curve1,parameter=rid,spline_type="catmull_rom",snap=1,label=rid)
    if len(curve1.path)>1:
        path=curve1.path
samples=[]
dist=[]
length=0.0
cross=0.0
best=1000
for n in range(1,len(path)):
    x,y,z=path[n-1]
    X,Y,Z=path[n]
    steps=max(1,int(math.ceil(math.sqrt((X-x)**2+(Z-z)**2)*1.6)))
    for i in range(steps+1):
        if i==0 and n>1:
            continue
        t=i/steps
        u=x+(X-x)*t
        v=z+(Z-z)*t
        if elevated:
            lock=max(0,min(1,(v+72)/20))*max(0,min(1,(30-abs(u))/12))
            u=u*(1-lock)+guide[-1][0]*lock
        if n==1 and i==0:
            u=guide[0][0]
            v=guide[0][2]
        if v>130:
            f=min(1,(v-130)/25)
            u=u*(1-f)+guide[-1][0]*f
        if n==len(path)-1 and i==steps:
            u=guide[-1][0]
            v=157
        # Offset the legacy curve handles to keep both wider bores separate.
        if elevated:
            u+=(1 if rid=="West" else -1)*max(0,min(1,(v+92)/35))
            if rid=="West":
                v-=4*max(0,min(1,(-v-40)/55))
        else:
            u+=(3 if rid=="East" else -3)*max(0,min(1,(v-88)/36))
        v+=SIDE*2*max(0,1-length/50)
        # Bring both carriageways into a shared section before the A93 seam.
        if v>112:
            blend=min(1,(v-112)/42)
            blend=blend*blend*(3-2*blend)
            target=(8 if elevated else 18)*(1 if guide[-1][0]>0 else -1)
            u+=blend*(target-u)
        u+=FORK*max(0,1-length/53)
        v+=SIDE*dz*min(1,max(0,(157-v)/95))
        if samples:
            a,b=samples[-1]
            length+=math.sqrt((u-a)**2+(v-b)**2)
        samples.append((u,v))
        dist.append(length)
        if elevated and abs(v)<best:
            best=abs(v)
            cross=length
pixels={}
marks={}
points=[]
for n in range(len(samples)):
    x,z=samples[n]
    s=dist[n]
    if int(s)%8<4:
        marks[(round(x),round(z))]=1
    h=0
    if elevated:
        h=max(0,10-int(max(0,abs(s-cross)-B)/(8 if s>cross else 12)))
    if routes.has_paint:
        fade=max(0,min(1,(min(s,length-s)-25)/20))
        if elevated:
            fade*=min(1,max(0,(abs(s-cross)-B-10)/20))
        h=round(h+fade*(routes.deck_y(rid,s,h)-h))
        if points:
            h=max(points[-1][1]-1,min(points[-1][1]+1,h))
    points.append([x,h,z])
    for a in range(round(x)-5,round(x)+6):
        for b in range(round(z)-5,round(z)+6):
            d=(a-x)**2+(b-z)**2
            radius=5.5
            if b<=157 and d<=radius**2 and d<pixels.get((a,b),(100,0))[0]:
                pixels[(a,b)]=(d,n)
routes.declare_route(rid,rid,group="Ramps",points=points,length=length,anchors=[["start",0,"fork"]])
for x,z in pixels:
    n=pixels[(x,z)][1]
    h=points[n][1]
    if abs(z)<=22+dz and abs(x)>12:
        h=0
    if abs(x)<=11 and abs(z)<B and elevated:
        h=10
    material=road
    if (x,z) in marks:
        material=paint
    if z>=144:
        material=paint if abs(x) in [8,13,18] and z%8<4 else road
    geo.set(x,h,z,material)
    if routes.has_paint:
        geo.add_to_group("CF/"+rid+"/"+str(int(round(dist[n]))),x,h,z)
