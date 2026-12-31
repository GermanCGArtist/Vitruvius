"""Run from repo root with pillow/numpy/nbtlib. Dallas High Five."""
import math, os, runpy, collections, json
from pathlib import Path
import numpy as np
import nbtlib

from PIL import Image,ImageDraw
D=Path(__file__).resolve().parents[1]
H=D/'highway'
H.mkdir(exist_ok=True)
palette=dict(road='basalt[axis=y]',stripe='white_concrete_powder',grass='grass_block',earth='dirt',base='stone_bricks',deck='smooth_stone',rail='polished_andesite_wall',edge='polished_andesite')
cells={}
routes={}
def put(part,x,y,z,m):
    cells[x,y,z]=(part,m)
palette.update(rail='stone_brick_wall',edge='stone_bricks',light='torch',post='smooth_stone')
for face in ('north','south','west','east'):
    palette['curb_'+face]='stone_brick_stairs[facing='+face+',half=bottom,shape=straight]'
    palette['lip_'+face]='cobblestone_stairs[facing='+face+',half=top,shape=straight]'
for axis,sides in [('x','east=true,west=true'),('z','north=true,south=true')]:
    palette['bars_'+axis]='iron_bars['+sides+']'

palette.update(beam='cut_sandstone',accent='orange_terracotta',cap='smooth_sandstone',pier='smooth_stone',band='cyan_terracotta',foot='stone_bricks')
END=298
dirs=[(1,0,'east'),(-1,0,'west'),(0,1,'south'),(0,-1,'north')]
near=[(i,j) for i in (-1,0,1) for j in (-1,0,1) if i or j]
def xy(u,v):return u,v
surf={}
columns=collections.defaultdict(dict)
lines=[]
def add(u,v,y,p,paint=False):
    x,z=xy(u,v)
    assert (x,y,z) not in surf,(u,v,y,p)
    surf[x,y,z]=(p,paint)
    columns[x,z][y]=p
for vertical,p,h in [(False,'LBJ',10),(True,'Central',0)]:
    for s in (-1,1):
        for i in range(-END,END+1):
            a=abs(i)
            lo=15 if a<260 else 2+round(13*min(1,max(0,(a-264)/30)))
            hi=29 if a<200 else 41-round(12*min(1,max(0,(a-232)/52)))
            for r in range(lo,hi+1):
                u,v=(s*r,i) if vertical else (i,s*r)
                paint=(r==22 and i%9<4) or (r in (16,28) and (lo==15 if r==16 else hi==29)) or (r==16 and lo<14 and i%9<4) or (r==28 and hi>30 and i%9<4)
                add(u,v,h,p,paint)
        lines.append([(s*22,i,h,p) if vertical else (i,s*22,h,p) for i in range(-END,END+1)])
# Each quadrant has one outer connector and one opposing left turn.
for s,t,top,c in [(-1,-1,20,78),(1,-1,30,51),(1,1,40,25),(-1,1,30,51)]:
    for left in (True,False):
        p={20:'Sky20',30:'Sky30',40:'Sky40'}[top] if left else 'Sweeps'
        end,off,corner=(260,-7,c) if left else (200,36,200)
        radius=corner-off
        def height(a,b):
            if not left:return round(10*math.atan2(max(0,corner-b),max(0,corner-a))/(math.pi/2))
            if a>80:return top-round((top-10)*(a-80)/(end-80))
            if b>80:return top-round(top*(b-80)/(end-80))
            return top
        for a in range(off-5,end):
            for b in range(off-5,end):
                d=math.hypot(max(0,corner-a),max(0,corner-b))-radius
                if abs(d)<=5.5:add(s*a,t*b,height(a,b),p)
        pts=[(a,off) for a in range(end-1,corner,-1)]
        pts.extend((round(corner-radius*math.sin(q)),round(corner-radius*math.cos(q))) for q in np.linspace(0,math.pi/2,600))
        pts.extend((off,b) for b in range(corner+1,end))
        lines.append([(s*a,t*b,height(a,b),p) for a,b in dict.fromkeys(pts)])
for k,ys in columns.items():
    yy=sorted(ys)
    assert all(b-a>=10 for a,b in zip(yy,yy[1:])),(k,ys)
print('Decks',len(surf),'overlapping projections',collections.Counter(map(len,columns.values())),flush=True)
def same(x,y,z):
    return any((x,y+j,z) in surf for j in (0,-1,1))
def cut(x,z):
    u=x-xy(0,z)[0]
    return (abs(u)>END and abs(z)<=30) or (abs(z)>END and abs(u)<=31)
edge={(x,y,z) for x,y,z in surf if any(not cut(x+i,z+j) and not same(x+i,y,z+j) for i,j in near)}
walls={}
soil=set()
banks={}
for (x,y,z),(p,mark) in surf.items():
    boundary=(x,y,z) in edge
    stripe=mark or any((x+i,y+w,z+j) in edge for i,j in near for w in (0,1,-1))
    put(p,x,y,z,'edge' if boundary else 'stripe' if stripe else 'road')
    put(p,x,y-1,z,'deck' if y>1 else 'base')
    if boundary:
        walls[x,y+1,z]=p
        if y>=3:
            put(p,x,y-1,z,'accent' if p.startswith('Sky') else 'band')
            put(p,x,y-2,z,'beam')
    if (p=='Sweeps' and y<=5) or (p.startswith('Sky') and y<=4):
        soil.add((x,-1,z))
        if boundary:banks[x,z]=y-1
# Hollow stepped toes are restricted to the low approaches.
for h in range(4,0,-1):
    for (x,z),v in list(banks.items()):
        if v!=h:continue
        for i,j in near:
            k=x+i,z+j
            if k not in columns:banks[k]=max(h-1,banks.get(k,-1))
for (x,z),h in banks.items():
    if (x,z) in columns:continue
    put('Banks',x,h,z,'earth')
    put('Banks',x,h-1,z,'base')
    soil.add((x,-1,z))
# Guardrails with actual cardinal block states and spaced iron panels.
for (x,y,z),p in list(walls.items()):
    if any((x+i,y+1,z+j) in walls for i,j,d in dirs):walls[x,y+1,z]=p
posts=set()
for (x,y,z),p in sorted(walls.items()):
    sides=[d for i,j,d in dirs if (x+i,y,z+j) in walls]
    key='rail_'+'_'.join(sides)
    up=set(sides) not in ({'east','west'},{'north','south'})
    palette[key]='stone_brick_wall['+','.join([k+'=low' for k in sides]+['up='+str(up).lower()])+']'
    put(p,x,y,z,key)
    if (x,y+1,z) in walls:continue
    if not any((x+i,z+j) in posts for i in range(-7,8) for j in range(-7,8) if i*i+j*j<57):
        posts.add((x,z))
        put(p,x,y+1,z,'cap')
    else:
        faces=[d for i,j,d in dirs if any((x+i,y+w,z+j) in walls for w in (0,1,-1))]
        k='panel_'+'_'.join(faces)
        palette[k]='iron_bars['+','.join(d+'=true' for d in faces)+']'
        put(p,x,y+1,z,k)
# Tapered crossheads with paired fluted shafts and a copper-colored collar.
placed=[]
for line in lines:
    last=-30
    for n,(u,v,h,p) in enumerate(line):
        if h<6 or n-last<22:continue
        x,z=xy(u,v)
        if any((x+i,z+j) in columns and min(columns[x+i,z+j])<h-2 for i in range(-4,5) for j in range(-4,5)):continue
        if any(abs(x-X)<7 and abs(z-Z)<7 for X,Z in placed):continue
        a,b,*_=line[min(n+3,len(line)-1)]
        X,Z=xy(a,b)
        horizontal=abs(X-x)>=abs(Z-z)
        def local(i,j):return (x+j,z+i) if horizontal else (x+i,z+j)
        if any(not same(*[local(i,0)[0],h,local(i,0)[1]]) for i in range(-3,4)):continue
        for i in range(-4,5):
            for j in range(-1,2):
                U,V=local(i,j)
                levels=[q for q in columns.get((U,V),{}) if abs(q-h)<=1]
                if not levels:continue
                for y in range(-1,min(levels)-1):
                    if (U,y,V) in cells:continue
                    if y>=h-3 and abs(i)<=4:m='cap'
                    elif y>=h-4 and abs(i)<=3:m='accent'
                    elif y<=0 and abs(i)<=3:m='foot'
                    elif abs(i) in (1,2) and (j==0 or abs(i)==2):m='pier'
                    else:continue
                    put('Piers',U,y,V,m)
        last=n
        placed.append((x,z))
print('Supports',len(placed),flush=True)
for line in lines:
    for u,v,h,p in line:
        x,z=xy(u,v)
        assert cells[x,h,z][1] in ('stripe','road'),(u,v,h,p,cells[x,h,z])
        assert all((x,h+j,z) not in cells for j in range(1,8)),(x,z,h,p)
from PIL import ImageColor
colors=dict(road='#414954',stripe='#fffde7',earth='#946643',base='#727278',deck='#afb4b4',light='#ffd672',post='#dde1dc',cap='#ffe0b0',accent='#bc5329',band='#478897')
def preview(group=None):
    im=Image.new('RGB',(721,721),'#172431')
    for (x,y,z),(p,m) in sorted(cells.items(),key=lambda item:item[0][1]):
        if not group or group==p:
            col=ImageColor.getrgb(colors.get(m,'#bd744c' if p.startswith('Sky') else '#8ab3bd'))
            im.putpixel((x+360,z+360),tuple(min(255,int(c*(.77+y*.011))) for c in col))
    return im
preview().save(D/'plan.png')
from lighting import illuminate
illuminate(cells,soil,near)
def export(name,parts):
    lines=['pave = block_state_input name="Pavement" block=minecraft:'+palette['road'],'paint = block_state_input name="Markings" block=minecraft:'+palette['stripe']]
    prev=''
    if len(parts)>1:parts=['HighFive']
    for part in parts:
        rows=collections.defaultdict(list)
        for (x,y,z),(group,m) in cells.items():
            if group==part or part=='HighFive':rows[m,y,z].append(x)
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

parts=sorted(set(p for p,m in cells.values()))
export('HighFive',parts)
for p in parts:
    export('HighFive_'+p,[p])
    preview(p).save(D/'stage'/(p+'.png'))
print(len(cells),collections.Counter(p for p,m in cells.values()))




