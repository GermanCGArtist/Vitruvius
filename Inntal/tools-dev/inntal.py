"""Run from repo root with pillow/numpy/nbtlib. All parts share the A8 crossing origin."""
import math, os, runpy, collections, json
from pathlib import Path
import numpy as np
import nbtlib
from sweep import sweep
from PIL import Image,ImageDraw
D=Path(__file__).resolve().parents[1]
H=D/'highway'
lib=runpy.run_path(str(D/'tools-dev/highway_assets.py'))
profile=2
outer_shoulder=1
exec(lib['ROAD_HELPERS'].split('def tunnel_bores')[0])
palette=dict(road='basalt[axis=y]',stripe='white_concrete_powder',grass='grass_block',earth='dirt',base='stone_bricks',deck='smooth_stone',rail='polished_andesite_wall',edge='polished_andesite')
for key,k in [('road','pavement'),('stripe','marking_block'),('base','subbase_block'),('deck','deck_block')]:
    palette[key]=lib['BLOCK_CONTROLS'][k][1].split(':')[1]
cells={}
routes={}
def put(part,x,y,z,m):
    cells[x,y,z]=(part,m)
def cubic(points):
    out=[points[0]]
    for j in range(0,len(points)-1,3):
        a,b,c,d=points[j:j+4]
        for i in range(1,81):
            t=i/80
            out.append(tuple(a[k]*(1-t)**3+3*b[k]*t*(1-t)**2+3*c[k]*t*t*(1-t)+d[k]*t**3 for k in range(2)))
    return [(x,0,z) for x,z in out]
def surface(part,x,z,y,m,bridge=False):
    put(part,x,y-1,z,'deck' if bridge else 'base')
    put(part,x,y,z,m)
    if m=='edge':
        put(part,x,y+1,z,'rail')
# The A93 continues straight across the A8. Only the two direct ramps
# peel away from the outer lanes. Dimensions are in local blocks.
X0,X1,FORK,END=-292,255,158,308
tapers=[(-1,-172,-1),(-1,-55,1),(1,-143,-1),(1,143,1)]
palette.update(rail='stone_brick_wall',edge='stone_bricks',light='torch',post='smooth_stone')
for face in ('north','south','west','east'):
    palette['curb_'+face]='stone_brick_stairs[facing='+face+',half=bottom,shape=straight]'
    palette['lip_'+face]='cobblestone_stairs[facing='+face+',half=top,shape=straight]'
for axis,sides in [('x','east=true,west=true'),('z','north=true,south=true')]:
    palette['bars_'+axis]='iron_bars['+sides+']'

def main():
    for part,lo,hi in [('A8',X0,X1),('A93',FORK,END)]:
        for i in range(lo,hi+1):
            for j in range(width_for('AT_GRADE')):
                d=j-25
                x,z=(i,d) if part=='A8' else (-d,i)
                kind=classify_column(j,50,'AT_GRADE')[0]
                m={'curb':'edge','edge':'stripe','dash':'stripe' if i%8<4 else 'road','verge':'earth','fence':'post'}.get(kind,'road')
                r=abs(d)
                if part=='A8':
                    for sign,start,step in tapers:
                        s=(i-start)*step
                        length=40 if start==-55 else 90
                        if 0<=s<length and d*sign>=12:
                            w=16+round(6*min(1,(length-s)/32))
                            m='earth' if r>w else 'edge' if r==w else 'stripe' if r==w-1 or (r==12 and i%8<4) else 'road'
                        elif -48<s<0 and d*sign>=12:
                            m='earth' if r>16 else 'edge' if r==16 else 'stripe' if r==12 else 'road'
                    # Keep fence ends and concrete supports outside the ramps.
                    if m=='post' and (abs(i)<13 or any(sign*d>0 and -65<=(i-start)*step<=92 for sign,start,step in tapers)):m='earth'
                elif i<FORK+60 and r<=20:
                    q=(i-FORK)/60
                    mid=round(10-2*q)
                    inner=round(1+2*q)
                    outer=round(19-3*q)
                    m='earth' if r<inner or r>outer else 'road'
                    if r in (inner,outer):m='edge'
                    elif r in (inner+1,round(18-6*q)) or (r==mid and i%8<4):m='stripe'
                    if r==20 and i>=FORK+32:m='post'
                surface(part,x,z,0,'earth' if m=='post' else m)

main()
paths={
'Loop':[(-55,-18),(-114,-18),(-116,-102),(-55,-102),(-26,-102),(-5,-81),(-5,-51),(-5,9),(-5,98),(-5,FORK-1)],
'West':[(-172,-18),(-131,-18),(-125,-114),(-55,-114),(-18,-114),(5,-88),(5,-51),(5,9),(5,98),(5,FORK-1)],
'South':[(-143,18),(-93,18),(-61,55),(-42,87),(-23,119),(-15,135),(-15,FORK-1)],
'East':[(143,18),(93,18),(61,55),(42,87),(23,119),(15,135),(15,FORK-1)]}
ABUT=35
SOUTH_RUN=8
NORTH_RUN=12
def ramp(name,path):
    elevated=name in ('Loop','West')
    frames,pixels=sweep(cubic(path),5)
    cross=min(range(len(frames)),key=lambda i:abs(frames[i][2]))
    heights=[max(0,10-max(0,abs(i-cross)-ABUT)//(SOUTH_RUN if i>cross else NORTH_RUN)) if elevated else 0 for i in range(len(frames))]
    routes[name]=[(round(x),heights[i],round(z)) for i,(x,y,z,dx,dz) in enumerate(frames)]
    for (x,z),(_,i,d) in pixels.items():
        y=heights[i]
        deck=elevated and abs(i-cross)<ABUT
        part='Flyover' if deck else name
        if abs(d)>4:continue
        if not deck:
            for yy in range(-1,4):cells.pop((x,yy,z),None)
            for yy in range(-1,y-1):
                put('Banks',x,yy,z,'earth')
        m='edge' if abs(d)==4 else 'stripe' if abs(d)==3 else 'road'
        if i<60 and abs(z)<21 and abs(d)==4 and abs(z)<17:m='road'
        if i<60 and abs(d)==3 and abs(z)<21:
            # One line diverges from the through shoulder at the nose.
            m='stripe' if abs(z)>=15 else 'road'
        surface(part,x,z,y,m,deck)
for name,path in paths.items():ramp(name,path)
# Fold the ramp boundary into the dashed divider and return its outer
# stripe to the normal shoulder over the final twelve blocks.
for sign,start,step in tapers:
    length=40 if start==-55 else 90
    for s in range(length):
        x=start+s*step
        r=16+round(6*min(1,(length-s)/32))
        if s<10:
            put('A8',x,0,sign*(15-(s+1)//4),'stripe')
        if length-s<=12:
            put('A8',x,0,sign*(r-1),'road')
            put('A8',x,0,sign*(r-1-round(3*(1-(length-s)/12))),'stripe')

# Spread the raised roadbed into stepped dirt terraces. Reserve the complete
# lower ramp corridor, including its verge, before adding any fill.
steps=[(1,0),(-1,0),(0,1),(0,-1)]
around=steps+[(1,1),(1,-1),(-1,1),(-1,-1)]
def distances(seeds,limit):
    result={k:0 for k in seeds}
    queue=collections.deque(result)
    while queue:
        x,z=queue.popleft()
        d=result[x,z]+1
        if d<=limit:
            for dx,dz in around:
                k=x+dx,z+dz
                if k not in result:
                    result[k]=d
                    queue.append(k)
    return result
clearance=distances([(x,z) for (x,y,z),(p,m) in cells.items() if p in ('South','East') and y==0],29)
# Borrow the source cross-section exactly. Adjust only the shaft height.
region=next(iter(nbtlib.load(str(D.parent/'.inn-backup/H.litematic'))['Regions'].values()))
assert tuple(map(int,region['Size'].values()))==(3,19,11)
mask=np.unpackbits(np.array(region['BlockStates'],dtype='<u8').view('u1'),bitorder='little')[::2][:627].reshape(19,11,3)
# Two independent portal frames per bearing line. Leave daylight
# between the smooth soffits. The outer toes sit beyond the A8 verges.
for center in (-6,6):
    for station in (-22,0,22):
        for y in range(1,9):
            for x,z in np.argwhere(mask[18 if y==8 else 0]):
                side=1 if center>0 else -1
                put('Flyover',side*(1+int(x)+int(x>=6)),y,station+int(z)-1,'deck')
                if x==5:put('Flyover',side*7,y,station+int(z)-1,'deck')
        for foot in ((2,11) if center>0 else (-11,-2)):
            for x in range(foot-1,foot+2):
                for z in range(station-1,station+2):
                    put('Flyover',x,1,z,'base')
                    if (x,0,z) not in cells:put('Banks',x,0,z,'earth')
    for z in range(1-ABUT,ABUT):
        side=1 if center>0 else -1
        for a in range(1,13):
            x=a*side
            put('Flyover',x,9,z,'deck')
            if a>=10:put('Flyover',x,10,z,'deck')
            if a in (1,12):
                put('Flyover',x,8,z,'deck' if abs(z) in (0,1,21,22,23) else 'lip_'+('east' if (a==1)==(side>0) else 'west'))
            elif a in (2,11):put('Flyover',x,8,z,'deck')
        if z%4==0:
            for a in (2,8):put('Flyover',a*side,11,z,'light')
for x in range(X0,X1+1,4):
    for z in (-12,-4,4,12):
        if cells.get((x,0,z),('',''))[1]=='stripe' and (x,1,z) not in cells:
            put('A8',x,1,z,'light')

# Connect voxel stair steps in the guardrails on the outside of each bend.
directions=[(1,0,'east'),(-1,0,'west'),(0,1,'south'),(0,-1,'north')]
for x in (-10,10):surface('A93',x,FORK-1,0,'edge')
# Process the underpass at its own elevation. Deck parapets are
# completed separately, after the ground level walls.
rails={(x,z):(y,p) for (x,y,z),(p,m) in cells.items() if m=='rail' and p!='Flyover'}
for (x,z),(y,p) in list(rails.items()):
    for dz in (-1,1):
        if (x+1,z+dz) not in rails or (x+1,z) in rails or (x,z+dz) in rails:continue
        for u,v in [(x+1,z),(x,z+dz)]:
            if cells.get((u,y-1,v),('',''))[1] in ('road','stripe','deck'):continue
            if cells.get((u,y,v),('Banks',''))[0]!='Banks':continue
            for yy in range(y,11):
                if cells.get((u,yy,v),('',''))[0]=='Banks':cells.pop((u,yy,v))
            surface(p,u,v,y-1,'edge')
            rails[u,v]=(y,p)
            break
# Trim a one-cell return at a triangular nose.
for (x,z),(y,p) in list(rails.items()):
    near=[(x+u,z+v) for u,v in steps if (x+u,z+v) in rails]
    if len(near)==1 and sum((near[0][0]+u,near[0][1]+v) in rails for u,v in steps)>=3:
        del rails[x,z]
        del cells[x,y,z]
        put(p,x,y-1,z,'stripe')
for (x,z),(y,p) in rails.items():
    sides=[]
    face=None
    for dx,dz,k in directions:
        other=rails.get((x+dx,z+dz))
        if other and abs(other[0]-y)<=1:
            sides.append(k)
            if other[0]>y:put(p,x,y+1,z,'rail')
        if cells.get((x-dx,y-1,z-dz),('',''))[1] in ('road','stripe'):face=k
    if face:put(p,x,y-1,z,'curb_'+face)
    post=set(sides) not in ({'east','west'},{'north','south'})
    key='rail_'+'_'.join(sides)
    palette[key]='stone_brick_wall['+','.join([k+'=low' for k in sides]+['up='+str(post).lower()])+']'
    put(p,x,y,z,key)
# Derive fences from the combined road boundaries so junctions stay open.
# Sweep a three-block verge beyond curbs, including the inside of the loop.
footprint={}
for (x,y,z),(p,m) in cells.items():
    if p in ('Flyover','Banks'):continue
    if m in ('edge','road','stripe') or m.startswith('curb_'):
        footprint[x,z]=(y,p)
for x in range(X0,X1+1):
    for z in range(-4,5):footprint[x,z]=(0,'A8')
for z in range(FORK,END+1):
    for x in range(-4,5):footprint[x,z]=(0,'A93')
for z in range(-FORK,FORK):
    if ABUT-4<=abs(z)<=ABUT+1:
        for x in range(-9,10):footprint[x,z]=(10,'Flyover' if abs(z)<ABUT else ('West' if x>=0 else 'Loop'))
    if ABUT+2<=z<FORK:footprint[0,z]=(max(0,10-(z-ABUT)//SOUTH_RUN),'West')
envelope=footprint.copy()
for iteration in range(3):
    expanded=envelope.copy()
    for (x,z),value in envelope.items():
        for dx,dz in around:
            expanded.setdefault((x+dx,z+dz),value)
    envelope=expanded
fences={}
for (x,z),(y,p) in envelope.items():
    if x<X0 or x>X1 or z>END:continue
    if abs(z)<ABUT and y>0:continue
    if (x,z) not in footprint:
        for yy in range(-1,y+1):
            if (x,yy,z) not in cells:put(p if y==0 else 'Banks',x,yy,z,'earth' if yy>=0 else 'base')
    if any((x+dx,z+dz) not in envelope for dx,dz in around):
        fences[x,z]=(y,p)
lower_fences=fences.copy()
upper_fences={(side*12,z):(10,'Flyover') for side in (-1,1) for z in range(1-ABUT,ABUT)}
# Connect panels explicitly so they render in the schematic viewer before
# Minecraft issues block updates. Posts take up changes in grade.
def panel(x,y,z,p,sides,post):
    key='panel_'+'_'.join(sides)
    palette[key]='iron_bars['+','.join(k+'=true' for k in sides)+']'
    for level in range(y,y+3):
        put(p,x,level,z,'post' if level==y or post else key)
all_fences={**lower_fences,**upper_fences}
# Index actual connected runs in three dimensions. Walk eight cells
# between posts, with one post at a grade break, never a diagonal band.
nodes={(x,y,z):p for (x,z),(y,p) in list(lower_fences.items())+list(upper_fences.items())}
adj={}
for x,y,z in nodes:
    adj[x,y,z]=[(k,(x+u,y+dy,z+v)) for u,v,k in directions for dy in (0,-1,1) if (x+u,y+dy,z+v) in nodes]
posts=set()
covered=set()
def place_post(k):
    if any((k[0]+u,k[1]+dy,k[2]+v) in posts for u,v in around for dy in (-1,0,1)):return
    posts.add(k)
    layer={k}
    for _ in range(8):
        covered.update(layer)
        layer={v for a in layer for side,v in adj[a] if v not in covered}
for k in sorted(nodes):
    if len(adj[k])==1 or any(v[1]<k[1] for side,v in adj[k]):place_post(k)
for k in sorted(nodes):
    if k not in covered:place_post(k)
for k,p in nodes.items():
    x,y,z=k
    panel(x,y,z,p,[side for side,v in adj[k]],k in posts)
fences={**lower_fences,**upper_fences}
# Add inside bridge parapets above the inner curbs.
for x in (-1,1):
    for z in range(1-ABUT,ABUT):
        panel(x,10,z,'Flyover',['south','north'],z%8==0 or abs(z)==ABUT-1)

# One horizontal voxel per vertical level. Grow from the finished verge,
# so a curve, a change in grade and a bridge end use the same rule.
# The two-block bearing at the abutment leaves seven levels under the trim.
crest={(x,z):h for (x,z),(h,part) in envelope.items()
       if h>0 and abs(z)>=ABUT and part in ('West','Loop')}
heightmap={k:min(h,8+abs(k[1])-ABUT) for k,h in crest.items()}
for level in range(max(crest.values()),0,-1):
    for x,z in [k for k,h in heightmap.items() if h==level]:
        for dx,dz in around:
            u,v=x+dx,z+dz
            if (u,v) in crest:continue
            if clearance.get((u,v),30)<5 or abs(v)<=25:continue
            if (u,v) in envelope and envelope[u,v][0]==0:continue
            heightmap[u,v]=max(heightmap.get((u,v),-1),level-1)
for (x,z),h in heightmap.items():
    if (x,z) in crest:continue
    for yy in range(-1,h+1):
        if (x,yy,z) not in cells:put('Banks',x,yy,z,'earth')
# Match walls only at the same elevation, including both ends of the span.
walls={k for k,(p,m) in cells.items() if m.startswith('rail')}
for x,y,z in sorted(walls):
    sides=[d for u,v,d in directions if (x+u,y,z+v) in walls or cells.get((x+u,y,z+v),('',''))[1]=='post']
    if not sides:continue
    key='rail_'+'_'.join(sides)
    up=set(sides) not in ({'east','west'},{'north','south'})
    palette[key]='stone_brick_wall['+','.join([k+'=low' for k in sides]+['up='+str(up).lower()])+']'
    put(cells[x,y,z][0],x,y,z,key)

# Retain the exposed dirt shell, with brick directly below each step.
soil={k for k,v in cells.items() if v==('Banks','earth')}
shell={(x,y,z) for x,y,z in soil if y>=0 and ((x,y+1,z) not in cells or ((x,z) not in crest and heightmap.get((x,z))==y))}
lining={(x,y-1,z) for x,y,z in shell}
for x,y,z in soil-shell:
    if (x,y,z) in lining or cells.get((x,y+1,z),('',''))[1] in ('post','basefoot','deck','earth') and (x,y+1,z) not in soil:
        put('Banks',x,y,z,'base')
    else:del cells[x,y,z]
# Clear obsolete construction pads. Lighting adds back only occupied pads.
for x,y,z in soil:
    if y==0 and cells.get((x,-1,z))==('Banks','base') and (x,-1,z) not in lining:
        del cells[x,-1,z]
for k in lining:
    if k not in cells:put('Banks',*k,'base')
print('Shell',len(shell),'of',len(soil),'bank cells, brick backing',len(lining))
# The envelope only reserves space. Build the median from the two
# actual curb heights so it follows the voxelized grade at each step.
median={}
for z in range(-FORK,FORK):
    if abs(z)<ABUT:
        h=10
        part='Flyover'
    else:
        if not all((x,z) in footprint for x in (-1,1)):continue
        heights=[y for x in (-1,1) for y in range(11)
                 if cells.get((x,y,z),('',''))[1].startswith(('edge','curb'))]
        if len(heights)!=2:continue
        h=max(heights)
        part='West'
    median[z]=h
    put(part,0,h,z,'deck' if part=='Flyover' else 'earth')
    put(part,0,h-1,z,'deck' if part=='Flyover' else 'base')
# Continuous full-block bearing across the last bank step, returned
# one block into the approach. No shafts inside the hollow bank.
for sign in (-1,1):
    for x in range(-12,13):
        for d in (ABUT-1,ABUT):
            put('Flyover',x,8,sign*d,'deck')
            if (x,9,sign*d) not in cells:put('Flyover',x,9,sign*d,'deck')
# Conservative block light. Treat even transparent structures as opaque.
from lighting import illuminate
illuminate(cells,soil,steps)
colors=dict(road='#414954',stripe='#fffde7',grass='#7e9f58',earth='#806348',edge='#8c969d',rail='#cad3d9',deck='#afb4b4',base='#727278')
colors.update(earth="#936448",post="#dde1dc",light="#ffd672")
for k in palette:colors.setdefault(k,colors['rail'] if k.startswith('rail') else '#a7b3b9')
def preview():
    im=Image.new('RGB',(590,460),'#253333')
    iso=Image.new('RGB',(1240,754),'#253333')
    draw=ImageDraw.Draw(iso)
    for (x,y,z),(p,m) in sorted(cells.items(),key=lambda item:item[0][1]):
        im.putpixel((x+313,z+134),tuple(bytes.fromhex(colors[m][1:])))
    for (x,y,z),(p,m) in sorted(cells.items(),key=lambda item:sum(item[0])):
        u=746+int((x-z)*1.2)
        v=335+int((x+z)*.73-y*2)
        draw.rectangle((u,v,u+2,v+2),fill=colors[m])
    im.resize((1770,1380),Image.Resampling.NEAREST).save(D/'plan.png')
    im.save(D/'stage/check.png')
    im.transpose(Image.Transpose.ROTATE_270).resize((920,1180),Image.Resampling.NEAREST).save(D/'sketch-view.png')
    iso.save(D/'perspective.png')
preview()

def export(name,parts):
    lines=['pave = block_state_input name="Pavement" block=minecraft:'+palette['road'],'paint = block_state_input name="Markings" block=minecraft:'+palette['stripe']]
    prev=''
    if len(parts)>1:parts=['Dreieck']
    for part in parts:
        rows=collections.defaultdict(list)
        for (x,y,z),(group,m) in cells.items():
            if group==part or part=='Dreieck':rows[m,y,z].append(x)
        spans=collections.defaultdict(list)
        for (m,y,z),xs in rows.items():
            x0=x1=min(xs)
            for x in sorted(xs)[1:]:
                if x!=x1+1:
                    spans[m,x0,y,x1].append(z)
                    x0=x
                x1=x
            spans[m,x0,y,x1].append(z)
        boxes=collections.defaultdict(list)
        for (m,x0,y,x1),zs in spans.items():
            a=b=min(zs)
            for z in sorted(zs)[1:]:
                if z!=b+1:
                    boxes[m].append((x0,y,a,x1,b))
                    a=z
                b=z
            boxes[m].append((x0,y,a,x1,b))
        lines+= [part+' = python name="'+part+'"','code '+part+' <<<','# @param asphalt block "Pavement" "minecraft:basalt[axis=y]"','# @param white block "Markings" "minecraft:white_concrete_powder"']
        for m,rs in boxes.items():
            mat={'road':'asphalt','stripe':'white'}.get(m,'"minecraft:'+palette[m]+'"')
            for i in range(0,len(rs),200):
                lines+=['for x,y,z,u,v in '+str(rs[i:i+200])+':','    geo.fill(x,y,z,u,y,v,'+mat+')']
        lines+=['>>>','set '+part+' asphalt=pave white=paint']
        if prev:
            lines+=['join'+part+' = merge upper='+part+' lower='+prev]
            prev='join'+part
        else:prev=part
    lines+=['output '+prev,'display '+prev,'arrange']
    (H/(name+'.vgs')).write_text('\n'.join(lines)+'\n',encoding='utf8')
parts=['A8','A93','West','Loop','East','South','Banks','Flyover']
export('Inntal',parts)
for p in parts:export('Inntal_'+p,[p])
print(len(cells),collections.Counter(p for p,m in cells.values()))








