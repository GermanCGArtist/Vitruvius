# Sample the route once per station. Carry the label out to the verge
# without letting the upper crossing steal the road below it.
cf_index={}
cf_profiles={}
cf_stations={}
cf_mixed=False
if routes.has_paint:
    for name in geo2.groups():
        if name[:3]!="CF/":
            continue
        parts=name.split("/")
        rid=parts[1]
        st=int(parts[2])
        mode=cf_resolve(rid,st)
        if mode=="AUTO" and viaduct:
            mode="BRIDGE"
        cf_stations[(rid,st)]=mode
        cf_profiles[name]=(rid,st,mode)
        for x,y,z in geo2.group(name):
            layer=1 if abs(x)<=29+dx and abs(z)<B and y>=6 else 0
            key=(x,z,layer)
            if key not in cf_index or rid[:1]=="A":
                cf_index[key]=(name,y)
    cf_mixed=len(cf_index)>0
    if not cf_mixed:
        validation.error("paint_routes","Missing road station groups")
    def cf_join():
        # At a fork the centreline changes owner. Close short unpainted
        # pockets between adjacent bore footprints and their verges.
        joins={}
        for x,z,layer in cf_index:
            name,h=cf_index[(x,z,layer)]
            rid,st,mode=cf_profiles[name]
            if mode not in ["LOW_TUNNEL","DEEP_TUNNEL"]:
                continue
            for u,v in [(1,0),(0,1),(1,1),(1,-1)]:
                gap=[]
                for i in range(1,min(mergegap,16)+2):
                    q=(x+i*u,z+i*v,layer)
                    if q not in cf_index:
                        break
                    n,H=cf_index[q]
                    R,S,M=cf_profiles[n]
                    if abs(H-h)>2:
                        break
                    if M in ["LOW_TUNNEL","DEEP_TUNNEL"]:
                        for j in range(len(gap)):
                            t=gap[j]
                            joins[t]=(name if 2*j<len(gap) else n,cf_index[t][1])
                        break
                    if cf_raw(R,S)!="AUTO":
                        break
                    gap.append(q)
        for k in joins:
            cf_index[k]=joins[k]
    front=cf_index
    for step in range(4):
        nxt={}
        for x,z,layer in front:
            for u,v in around:
                k=(x+u,z+v,layer)
                if k not in cf_index and k not in nxt:
                    nxt[k]=front[(x,z,layer)]
        for k in nxt:
            cf_index[k]=nxt[k]
        front=nxt
    # The fork sill can belong to a different route from its lanes.
    # Heal its short gaps after the verge expansion as well.
    if mergegap>0:
        cf_join()
def cf_key(x,z,y):
    layer=1 if abs(x)<=29+dx and abs(z)<B and y>=6 else 0
    return (x,z,layer)
def cf_pick(x,z,y):
    k=cf_key(x,z,y)
    if k in cf_index:
        return cf_profiles[cf_index[k][0]]
    return ("",0,"BRIDGE" if viaduct else "AUTO")
def cf_mode(x,z,y):
    return cf_pick(x,z,y)[2]
