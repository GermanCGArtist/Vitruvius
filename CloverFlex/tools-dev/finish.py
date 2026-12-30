# The lower road and flyover share X/Z. Keep their masks separate.
def bridge(x,y,z):
    return y==10 and abs(x)<=26+dx and abs(z)<B
outside={}
env={}
for x,y,z,m in geo1.blocks():
    group=1 if bridge(x,y,z) else 0
    key=(x,z,group)
    if key in env:
        validation.error("overlap","A curve overlaps another road at a different height")
    env[key]=y
front={}
for key in env:
    x,z,g=key
    y=env[key]
    if abs(x)>=E+dx or abs(z)>=E+dz:
        continue
    for u,v in around:
        if (x+u,z+v,g) not in env:
            if abs(x+u)<=26+dx and abs(abs(z)-B)<=1 and (x+u,z+v,1-g) in env and env[(x+u,z+v,1-g)]==y:
                continue
            front[key]=y
            break
for key in front:
    x,z,g=key
    h=front[key]
    geo.set(x,h,z,"minecraft:gold_block")
    if abs(x)<263+dx and abs(z)<263+dz:
        for u,v,d in dirs:
            k=(x+u,z+v,g)
            if k in env and k not in front:
                y=env[k]
                if geo1.get(x+u,y,z+v)==road:
                    geo.set(x+u,y,z+v,paint)
for x,y,z,m in geo1.blocks():
    if m==edge:
        geo.set(x,y,z,"minecraft:gold_block")
    if bridge(x,y,z):
        geo.set(x,9,z,deck)
        if m==dirt:
            geo.set(x,y,z,deck)
    else:
        geo.set(x,y-1,z,edge)
for step in range(3):
    nextrow={}
    for key in front:
        x,z,g=key
        for u,v in around:
            X=x+u
            Z=z+v
            if abs(X)<=E+dx and abs(Z)<=E+dz and (X,Z,g) not in env:
                if abs(X)<=29+dx and abs(Z)<B and g==0 and front[key]>0:
                    continue
                if g==1 and abs(Z)>=B:
                    continue
                nextrow[(X,Z,g)]=front[key]
    for key in nextrow:
        x,z,g=key
        h=nextrow[key]
        env[key]=h
        geo.set(x,h-1,z,deck if g else edge)
        geo.set(x,h,z,deck if g else dirt)
    front=nextrow
for key in front:
    x,z,g=key
    h=front[key]
    for u,v in around:
        if (x+u,z+v,g) not in env and abs(x+u)<=E+dx and abs(z+v)<=E+dz:
            if abs(x+u)<=29+dx and abs(abs(z)-B)<=1 and (x+u,z+v,1-g) in env and env[(x+u,z+v,1-g)]==10:
                continue
            geo.set(x,h,z,"minecraft:diamond_block")
            break
