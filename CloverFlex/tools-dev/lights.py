# Edge and median lighting plus pads in hollow approach interiors.
torch="minecraft:torch"
for x,y,z,m in geo1.blocks():
    if m==paint and not geo1.has(x,y+1,z):
        border=False
        for u,v,d in dirs:
            block=geo1.get(x+u,y,z+v)
            if block is not None and ("stairs" in block or block==deck):
                border=True
        axis=x if abs(x)>abs(z) else z
        if abs(x)<=26+dx and abs(z)<=26+dz:
            axis=z if y==10 else x
        if axis%7==0 or (abs(axis)>=220 and axis%6==0) or (border and abs(x)>26+dx and abs(z)>26+dz and (x+z)%11==0):
            geo.set(x,y+1,z,torch)
    if m==dirt and not geo1.has(x,y+1,z) and ((x+3*z)%29==0 or (y>0 and (x+3*z)%17==0)):
        geo.set(x,y+1,z,torch)
    if not viaduct and not routes.has_paint and y>=1 and (m==edge or m==dirt or m==deck) and (x+3*z)%23==0 and not geo1.has(x,0,z) and not geo1.has(x,-1,z):
        ground=routes.fallback_y(cutheight)
        if terrain.has_data and terrain.loaded(x,z):
            actual=terrain.solid_y(x,z)
            if actual is not None:
                ground=actual
        if not earthworks or not trench or ground<0:
            geo.set(x,-1,z,edge)
            geo.set(x,0,z,torch)
    if not viaduct and not routes.has_paint and m==deck and y>=2 and not geo1.has(x,y+1,z) and not geo1.has(x,y+2,z):
        if (abs(x)>2 or (x==1 and z%9==0)) and geo1.get(x,y-1,z)==deck and geo1.get(x,y-2,z)==deck:
            geo.set(x,y+1,z,torch)



