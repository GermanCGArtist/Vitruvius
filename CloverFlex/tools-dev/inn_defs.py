from pathlib import Path
"""Inntal route templates for build.py --inntal."""
import math
curves=['A8','A93','Loop','West','South','East']
paths={
'Loop':[(-55,-18),(-114,-18),(-116,-102),(-55,-102),(-26,-102),(-5,-81),(-5,-51),(-5,9),(-5,98),(-5,157)],
'West':[(-172,-18),(-131,-18),(-125,-114),(-55,-114),(-18,-114),(5,-88),(5,-51),(5,9),(5,98),(5,157)],
'South':[(-143,18),(-93,18),(-61,55),(-42,87),(-23,119),(-15,135),(-15,157)],
'East':[(143,18),(93,18),(61,55),(42,87),(23,119),(15,135),(15,157)]}
def presets():
 out={'A8':[[x,0,0] for x in [-292,-245,-190,0,160,210,255]],'A93':[[0,0,z] for z in [158,194,228,270,308]]}
 for name,points in paths.items():
    line=[]
    for i in range(0,len(points)-1,3):
        length=sum(math.dist(a,b) for a,b in zip(points[i:i+3],points[i+1:i+4]))
        steps=math.ceil(length/15)
        for j in range(steps):
            t=j/steps
            u=1-t
            x,z=[round(sum(w*p[k] for w,p in zip([u**3,3*t*u*u,3*t*t*u,t**3],points[i:i+4]))) for k in (0,1)]
            if not line or line[-1]!=[x,0,z]:line.append([x,0,z])
    x,z=points[-1]
    out[name]=line+[[x,0,z]]
 return out
def adapt(name,s):
 s=s.replace('29+dx','14').replace('26+dx','11').replace('29+dz','25+dz').replace('30+dz','26+dz').replace('31+dz','30+dz').replace('31-dz','30-dz')
 if name=='common':s=s.replace('B=43+dz','B=40+dz').replace('E=274','E=308')
 if name=='finish':
    # The ramps end with separate masks. The A93 median continues between them.
    s=s.replace('    y=env[key]\n    if abs(x)>=', '    y=env[key]\n    if z==158 and abs(x)<3:\n        continue\n    if abs(x)>=')
    s=s.replace('abs(x)>=E+dx or abs(z)>=E+dz','x<=-292 or x>=255 or z>=308').replace('abs(X)<=E+dx and abs(Z)<=E+dz','-292<=X and X<=255 and Z<=308').replace('abs(x+u)<=E+dx and abs(z+v)<=E+dz','-292<=x+u and x+u<=255 and z+v<=308')
    s+="\n"+Path(__file__).with_name('inn_noses.py').read_text()
 if name=='bank':s=s.replace('[8+dx//2,22+dx]','[7]').replace('abs(i)>=3','2<=abs(i)<=4').replace('abs(i)==4','abs(i)==3')
 if name=='elevated':
    s=s.replace('for offset in [(8 if crossing else 9)+extra//2,22+extra]:','for offset in ([7] if vertical and station<158 else [9+extra//2]):').replace('if vertical and station!=0','if vertical and not crossing and station!=0')
    s=s.replace('if abs(abs(i)-radius)<=1:', 'leg=3 if u==1 and abs(x)==7 and z<158 else radius\n            if abs(abs(i)-leg)<=1:').replace('abs(i)==radius','abs(i)==leg')
    s=s.replace('if base<h-1:', 'if piermin>0:\n                    base=min(base,h+1-piermin)\n                if base<h-1:')
 if name=='bank':
    s=s.replace('and y>0:', 'and (y>0 or bankdepth>0 or terrain.has_data):')
    s=s.replace('for h in range(10,0,-1):','for h in range(10,-max(bankdepth,48 if terrain.has_data else 0),-1):')
    s=s.replace('                    newrow[k]=h-1',"""                    if h<=0:
                        if abs(x+u)<=w and abs(z+v)<B:
                            continue
                        toe=-bankdepth
                        if terrain.has_data and terrain.loaded(x+u,z+v):
                            bed=terrain.solid_y(x+u,z+v)
                            if bed is not None:
                                toe=min(toe,bed)
                        if h<=toe:
                            continue
                    newrow[k]=h-1""")
    s=s.replace('if has_paint and terrain.has_data','if terrain.has_data').replace('                    geo.fill(x,pier_base', '                    if piermin>0:\n                        pier_base=min(pier_base,10-piermin)\n                    geo.fill(x,pier_base')
    s+="""
# Continuous stepped abutments under the last eight deck stations.
for sign in [-1,1]:
    for x in range(-w,w+1):
        if cf_mode(x,sign*(B+1),10)=="BRIDGE":
            continue
        for rise in range(9):
            z=sign*(B-8+rise)
            if geo.has(x,rise,z):
                continue
            geo.set(x,rise,z,dirt)
            geo.set(x,rise-1,z,edge)
            geo.add_to_group("Earthworks/dirt",x,rise,z)
"""
 if name=='paint_bank':
    # Preserve grade. Support only the missing ground under a painted road.
    s=s.replace('if mode!="EMBANKMENT":','if mode not in ["EMBANKMENT","AT_GRADE","OPEN_CUTTING"]:')
    s=s.replace('        base=routes.embankment_base(rid,st,y,ground)[0]', """        if mode in ["AT_GRADE","OPEN_CUTTING"]:
            bed=None
            if terrain.has_data and terrain.loaded(x,z):
                bed=terrain.solid_y(x,z)
            if bed is None:
                bed=-bankdepth if bankdepth>0 else min(-4,routes.fallback_y(0))
            if bed>=y-1:
                continue
            base=max(y-96,bed-1)
        else:
            base=routes.embankment_base(rid,st,y,ground)[0]""")
    s=s.replace('if cf_mode(X,Z,footprint[k]+1)!="BRIDGE":','if cf_mode(X,Z,footprint[k]+1) not in ["BRIDGE","AT_GRADE","AUTO"]:')
    s=s.replace('base=max(y-96,min(y-1,base))','base=max(y-96,min(y-1,base,-bankdepth if bankdepth>0 and mode=="EMBANKMENT" else base))')
 if name=='heavy':
    s=s.replace('if (earthworks and not viaduct) or (cf_mixed and not draft):','if earthworks and not draft:')
    s=s[:s.index('        if cf_mixed and col not in covered')]+s[s.index('        if col in dam and col not in covered'):]
    s=s.replace('        top=tops.get(col,ground)',"""        if col not in covered and abs(x)<=14 and 25+dz<abs(z)<B:
            bottom=max(0,abs(z)-B+8)
            ground=max(ground,10+canopy)
        if col not in covered and (col not in dam or col in cuts or col in portalCuts):
            ground=max(ground,tops.get(col,bottom)+canopy)
        top=tops.get(col,ground)""")
 if name=='trench':
    s=s.replace('            if lo<=surface:', '            if k in apron:\n                surface=max(surface,lo+canopy)\n            if lo<=surface:')
 if name=='bank':
    # Join the abutment to both painted approaches even at a mode boundary.
    s=s.replace('cf_mode(x,s*B,10)!="AUTO"', 'cf_mode(x,s*B,10) in ["BRIDGE","LOW_TUNNEL","DEEP_TUNNEL"]')
    s=s.replace('not in ["AUTO","EMBANKMENT"]','not in ["AUTO","EMBANKMENT","AT_GRADE","OPEN_CUTTING"]')
 if name=='heavy':
    s=s.replace('    # TUNNELS',"""    # A buried bank can share a column with a separate deck.
    # Excavate from the road backing instead of the bottom of the fill.
    for k in tops:
        x,z=k
        if k in dam:
            dam.pop(k)
        if abs(x)<=14 and abs(z)<=25+dz and geo1.get(x,0,z) in [road,paint]:
            floors[k]=-1
        else:
            floors[k]=tops[k]-1
    # TUNNELS""")
    s=s.replace('    cuts={}', '    cuts={}\n    openTop={}')
    s=s.replace('        top=tops.get(col,ground)', '        ground=max(ground,openTop.get(col,ground))\n        top=tops.get(col,ground)')
    s=s.replace('        top=tops.get(col,ground)', """        if col not in covered and col not in dam and col not in portalCuts:
            if col not in cuts:
                ground=max(ground,bottom+1+clearance,bottom+1+cutmin)
            elif cutmin>0:
                ground=max(ground,cutmin)
        top=tops.get(col,ground)""")
 if name=='trench':
    s=s.replace('m==deck and geo1.get(x,y-1,z)==edge','m==deck and geo1.get(x,y-1,z) in [edge,deck]').replace('limit=64 if terrain.has_data else max(1,eff_cut_t)','limit=64 if terrain.has_data else max(1,eff_cut_t,cutmin)').replace('                    if level<g','                    g=max(g,cutmin)\n                    if level<g')
    extra=Path(__file__).with_name('inn_open_cut.py').read_text().rstrip()
    s=s.replace('    for k in cuts:', '    '+extra.replace('\n','\n    ')+'\n    for k in cuts:')
 if name=='groups':s=Path(__file__).with_name('inn_links.py').read_text()+'\n'+s
 if name=='paint_map':
    s=s.replace("            key=(x,z,layer)", """            if layer==1 and mode in ["EMBANKMENT","OPEN_CUTTING","RETAINED_TRENCH","AT_GRADE"]:
                protected=name+"/crossing"
                cf_profiles[protected]=(rid,st,"BRIDGE" if viaduct else "AUTO")
                cf_index[(x,z,layer)]=(protected,y)
                continue
            key=(x,z,layer)""")
 if name=='tunnels':
    # Close internal pockets at Y junctions before calculating wall distances.
    s=s.replace('            # Measure from the lining',"""            unused={}
            for k in cells:
                if k not in lanes and k not in walls and k not in gutters and k not in shoulders:
                    unused[k]=True
            for k in list(unused):
                if k not in unused:
                    continue
                pocket=[k]
                unused.pop(k)
                exposed=False
                for X,Z in pocket:
                    for u,v,d in dirs:
                        p=(X+u,Z+v)
                        if p not in cells:
                            exposed=True
                        elif p in unused:
                            unused.pop(p)
                            pocket.append(p)
                if not exposed:
                    for p in pocket:
                        shoulders[p]="north"
            # Measure from the lining""")
    s=s.replace('                    if sides>=3:',"""                    # A second covered run on the far side is a join, not a portal.
                    if sides>=3 or (mergegap>0 and ((x-1,z) in opening and (x+1,z) in opening and (x-1,z) not in daylight and (x+1,z) not in daylight or (x,z-1) in opening and (x,z+1) in opening and (x,z-1) not in daylight and (x,z+1) not in daylight)):""")

    s=s[:s.index('        if full:\n            expanded=')]+s[s.index('        stairs={}'): ]
 return s
