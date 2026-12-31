# Resolve the final visible neighbours after trimming, tunnel and portal passes.
geo.clear()
cardinal=["east","south","west","north"]
for x,y,z,m in geo1.blocks():
    wall=m[:26]=="minecraft:stone_brick_wall"
    if wall or m[:19]=="minecraft:iron_bars":
        sides=[]
        links=[]
        for u,v,d in dirs:
            neighbour=geo1.get(x+u,y,z+v)
            connected=False
            if neighbour is not None:
                if wall:
                    connected=neighbour[:26]=="minecraft:stone_brick_wall" or neighbour==edge
                else:
                    connected=neighbour[:19]=="minecraft:iron_bars" or neighbour==deck
            links.append(connected)
            face=cardinal[(cardinal.index(d)+railturn)%4]
            if wall:
                sides.append(face+("=low" if connected else "=none"))
            else:
                sides.append(face+("=true" if connected else "=false"))
        if wall:
            straight=links==[True,True,False,False] or links==[False,False,True,True]
            sides.append("up=false" if straight else "up=true")
        m=("minecraft:stone_brick_wall[" if wall else "minecraft:iron_bars[")+",".join(sides)+"]"
    geo.set(x,y,z,m)
