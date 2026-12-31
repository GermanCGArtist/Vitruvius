vertical=VERTICAL
lo=158 if vertical else -292
hi=308 if vertical else 255
guide=GUIDE
if curve1 is not None:
    handles.curve("axis",curve=curve1,parameter="SOCKET",spline_type="catmull_rom",snap=1,label="SOCKET")
    if len(curve1.path)>1:
        guide=curve1.path
offset={}
for n in range(1,len(guide)):
    x,y,z=guide[n-1]
    X,Y,Z=guide[n]
    if vertical:
        x,z=z,x
        X,Z=Z,X
    for i in range(max(lo,int(x)),min(hi,int(X))+1):
        offset[i]=z+(Z-z)*(i-x)/max(1,X-x)
extra=dx if vertical else dz
for side in [-1,1]:
    rid=("A93.NB" if side>0 else "A93.SB") if vertical else ("A8.EB" if side>0 else "A8.WB")
    other=("A93.SB" if side>0 else "A93.NB") if vertical else ("A8.WB" if side>0 else "A8.EB")
    points=[]
    st=0.0
    shift=0
    h=0
    for i in range(lo,hi+1):
        fade=max(0,min(1,(i-183)/40 if vertical else (abs(i)-200)/40))
        target=round(fade*offset.get(i,0))
        prev=shift
        shift=max(prev-1,min(prev+1,target))
        if i>lo:
            st+=math.sqrt(1+(shift-prev)**2)
        if routes.has_paint:
            goal=round(fade*routes.deck_y(rid,st,0))
            h=max(h-1,min(h+1,goal))
        center=shift+side*(8+extra//2)
        points.append([center,h,i] if vertical else [i,h,center])
        mode=cf_resolve(rid,st) if routes.has_paint else "AUTO"
        split=mode=="BRIDGE" or (mode=="AUTO" and viaduct)
        tag="CF/"+rid+"/"+str(int(round(st)))
        joined=False
        auxiliary=0
        width=16+extra
        if vertical:
            # Four branch lanes taper into the configured A93 through section.
            width=23+round((extra-7)*min(1,max(0,(i-180)/100)))
        else:
            for sign,start,step in [(-1,-172+westfork,-1),(-1,-55+loopfork,1),(1,-143+southfork,-1),(1,143+eastfork,1)]:
                dist=(i-start)*step
                run=94
                if side==sign and -38<=dist<=0:
                    joined=True
                if side==sign and -10<=dist<run:
                    # Reuse the paved shoulder first, then move the barrier
                    # with the lane edge. Ease both ends of the painted flare.
                    dashEnd=dist+(3-i%8 if step>0 else i%8)
                    f=min(1,(run-dist)/16)
                    auxiliary=round(4*f*f*(3-2*f))
                    auxiliary+=round(4*min(1,max(0,(run-dist-28)/36)))
                    flare=round(4*max(0,1-abs(dist)/24))
                    # Leave a one-station buffer for the diagonal curb mask.
                    width=16+extra+round(max(0,auxiliary-3+flare)*min(1,(dist+10)/10))
                    if dist>=0:
                        prevF=min(1,(run-dist+1)/16)
                        width=max(width,13+extra+round(4*prevF*prevF*(3-2*prevF)))
        for j in range(0 if side>0 else 1,width+1):
            m=road
            if j<3:
                m=dirt
                if split:
                    m="minecraft:emerald_block" if j<2 else "minecraft:diamond_block"
            elif j==3 or j==width:
                m=edge
            elif j==4 or j==width-1 or (j%4==0 and j<12+extra and i%8<4):
                m=paint
            elif j==12+extra and (width==16+extra or i%8<4):
                m=paint
            if vertical and 4<j<width-1:
                stripe=width-4+round(3*max(0,1-(i-158)/34))
                m=road
                if j==stripe or (i%8<4 and (j==8 or (j==12+round(max(0,1-(i-158)/32)) and stripe>=15) or (j==16+round(2*max(0,1-(i-158)/32)) and stripe>=19))):
                    m=paint
            if not vertical and j>=12+extra and j<width and auxiliary>0:
                stripe=min(width-1,12+extra+auxiliary)
                m=road
                if j==stripe or (i%8<4 and j%4==0 and j<=stripe-4 and dashEnd<=(81 if j==12+extra else 34)):
                    m=paint
            if joined and j==width:
                m=road
            x=shift+j*side if vertical else i
            z=i if vertical else shift+j*side
            shoulder=(vertical and i>=164) or (not vertical)
            if shoulder and j==width-1 and (vertical or auxiliary<3):
                m=road
            geo.set(x,h,z,m)
            if shoulder and width-2<=j<width and m==road:
                geo.add_to_group("UnmarkedShoulder",x,h,z)
            if routes.has_paint:
                geo.add_to_group(tag,x,h,z)
    routes.declare_route(rid,rid,group="SOCKET",paired=other,length=st,points=points,anchors=[["start",0,"end"]])
