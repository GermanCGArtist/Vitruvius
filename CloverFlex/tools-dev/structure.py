# Resolve once per route metre, before generating median markers or solids.
cf_cache={}
def cf_raw(rid,s):
    key=(rid,s)
    if key not in cf_cache:
        mode=routes.mode(rid,s,"AUTO")
        if routes.value(rid,"portal_mask",s,0.0)>=0.5:
            mode="OPEN_CUTTING"
        cf_cache[key]=mode
    return cf_cache[key]
def cf_resolve(rid,s):
    s=int(round(s))
    mode=cf_raw(rid,s)
    # Reserve the upper span including the two outer support frames.
    if rid[:3]=="A99" and abs(s-E-dz)<=B+16 and mode in ["EMBANKMENT","AT_GRADE","RETAINED_TRENCH","OPEN_CUTTING"]:
        return "BRIDGE" if viaduct else "AUTO"
    if mode=="AUTO" and mergegap>0:
        # Heal only small unassigned gaps between two painted bores.
        ends=[]
        for sign in [-1,1]:
            for i in range(1,mergegap+1):
                m=cf_raw(rid,s+i*sign)
                if m!="AUTO":
                    if m in ["LOW_TUNNEL","DEEP_TUNNEL"]:
                        ends.append((i,m))
                    break
        if len(ends)==2 and ends[0][0]+ends[1][0]<=mergegap+1:
            return ends[0][1] if ends[0][0]<=ends[1][0] else ends[1][1]
    return mode
