# Integer X runs, then coalesce identical runs across adjacent Z rows.
# No terrain writes. Regions are linked to the instance transform in SceneOutput.
routes.declare_route("A94.EB","A94 Eastbound",group="A94",paired="A94.WB",length=float(2*(E+dx)),points=[[-E-dx,0,12],[E+dx,0,12]],anchors=[["west",0,"end"],["center",float(E+dx),"junction"],["east",float(2*(E+dx)),"end"]])
routes.declare_route("A94.WB","A94 Westbound",group="A94",paired="A94.EB",length=float(2*(E+dx)),points=[[-E-dx,0,-12],[E+dx,0,-12]],anchors=[["west",0,"end"],["center",float(E+dx),"junction"],["east",float(2*(E+dx)),"end"]])
routes.declare_route("A99.NB","A99 Northbound",group="A99",paired="A99.SB",length=float(2*(E+dz)),points=[[12,10,-E-dz],[12,10,E+dz]],anchors=[["north",0,"end"],["center",float(E+dz),"junction"],["south",float(2*(E+dz)),"end"]])
routes.declare_route("A99.SB","A99 Southbound",group="A99",paired="A99.NB",length=float(2*(E+dz)),points=[[-12,10,-E-dz],[-12,10,E+dz]],anchors=[["north",0,"end"],["center",float(E+dz),"junction"],["south",float(2*(E+dz)),"end"]])
for q in ["NW","NE","SW","SE"]:
    routes.declare_route("Loop_"+q,"Loop "+q,group="Loops",length=180.0,anchors=[["start",0,"fork"],["end",180,"merge"]])
    routes.declare_route("Direct_"+q,"Direct "+q,group="Directs",length=280.0,anchors=[["start",0,"fork"],["end",280,"merge"]])
routes.declare_channel("structure_mode","Structure Mode","ENUM",min=0.0,max=7.0,default=0.0,values=CF_MODES,blend="CONFIDENCE")
routes.declare_channel("grade_offset","Grade Offset","NUMERIC_TARGET",units="blocks",min=-16.0,max=16.0,default=0.0,blend="ADD")
routes.declare_channel("embankment_depth","Embankment Extra Depth","NUMERIC_TARGET",units="blocks",min=0.0,max=48.0,default=0.0,blend="REPLACE")
routes.declare_channel("embankment_slope","Embankment Slope","SCALAR",units="H:V",min=0.5,max=4.0,default=1.0,blend="REPLACE")
routes.declare_channel("portal_mask","Portal Mask","MASK",min=0.0,max=1.0,default=0.0,blend="MAX")
if earthworks:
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
    # TRENCH
    # The lower road needs continuous open bays, including between H-frame legs.
    for x in range(-29-dx,30+dx):
        for sign in [-1,1]:
            for a in range(30+dz,B-7):
                k=(x,sign*a)
                if k not in covered:
                    floors[k]=min(1,floors.get(k,1))
    # Flare the exposed end faces into the adjoining trench, one step per block.
    if trench and not full:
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
        top=tops.get(col,ground)
        if bottom<=min(top,ground):
            key=("DIG",bottom,min(top,ground),z)
            if key not in rows:
                rows[key]=[]
            rows[key].append(x)
        if col in tops:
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

