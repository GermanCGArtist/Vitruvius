walls={}
fences={}
for x,y,z,m in geo1.blocks():
    if m=="minecraft:gold_block":
        walls[(x,y+1,z)]=1
        geo.set(x,y,z,edge)
        for u,v,d in dirs:
            if geo1.get(x-u,y,z-v) in [paint,road]:
                geo.set(x,y,z,"minecraft:stone_brick_stairs[facing="+d+",half=bottom,shape=straight]")
                break
    if m in ["minecraft:diamond_block","minecraft:lapis_block","minecraft:lapis_ore"]:
        fences[(x,y,z)]=1
# Remove only one-cell dead-end spurs backed by a three-way corner.
for net in [walls,fences]:
    for x,y,z in list(net):
        if abs(x)<E+dx and abs(z)<E+dz:
            links=[]
            for u,v,d in dirs:
                for dh in [0,-1,1]:
                    if (x+u,y+dh,z+v) in net:
                        links.append((x+u,y+dh,z+v))
                        break
            if len(links)==1:
                X,Y,Z=links[0]
                count=0
                for u,v,d in dirs:
                    for dh in [0,1,-1]:
                        if (X+u,Y+dh,Z+v) in net:
                            count+=1
                            break
                if count>=3:
                    net.pop((x,y,z))
                    if geo1.get(x,y,z) in ["minecraft:diamond_block","minecraft:lapis_block","minecraft:lapis_ore"]:
                        geo.set(x,y,z,deck)
                    else:
                        geo.set(x,y-1,z,edge)
for x,y,z in list(walls):
    for u,v,d in dirs:
        if (x+u,y+1,z+v) in walls:
            walls[(x,y+1,z)]=1
for x,y,z in walls:
    sides=[]
    for u,v,d in dirs:
        if (x+u,y,z+v) in walls:
            sides.append(d+"=low")
    up="true"
    if sides==["east=low","west=low"] or sides==["south=low","north=low"]:
        up="false"
    sides.append("up="+up)
    geo.set(x,y,z,"minecraft:stone_brick_wall["+",".join(sides)+"]")
taken={}
for x,y,z in sorted(fences):
    sides=[]
    for u,v,d in dirs:
        for j in [0,-1,1,2,-2]:
            if (x+u,y+j,z+v) in fences:
                if j==2:
                    geo.set(x,y+3,z,deck)
                sides.append(d+"=true")
                break
    geo.set(x,y,z,deck)
    marker=geo1.get(x,y,z)
    if marker=="minecraft:lapis_block" or (marker!="minecraft:lapis_ore" and (x,y,z) not in taken):
        geo.fill(x,y+1,z,x,y+2,z,deck)
        for i in range(-7,8):
            for j in range(-7,8):
                if i*i+j*j<57:
                    for h in range(-2,3):
                        taken[(x+i,y+h,z+j)]=1
    else:
        geo.fill(x,y+1,z,x,y+2,z,"minecraft:iron_bars["+",".join(sides)+"]")
