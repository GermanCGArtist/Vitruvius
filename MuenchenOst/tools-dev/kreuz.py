"""Run from repo root with pillow/numpy/nbtlib. A99 over A94."""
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
palette.update(rail='stone_brick_wall',edge='stone_bricks',light='torch',post='smooth_stone')
for face in ('north','south','west','east'):
    palette['curb_'+face]='stone_brick_stairs[facing='+face+',half=bottom,shape=straight]'
    palette['lip_'+face]='cobblestone_stairs[facing='+face+',half=top,shape=straight]'
for axis,sides in [('x','east=true,west=true'),('z','north=true,south=true')]:
    palette['bars_'+axis]='iron_bars['+sides+']'

region=next(iter(nbtlib.load(str(D.parent/'.inn-backup/H.litematic'))['Regions'].values()))
assert tuple(map(int,region['Size'].values()))==(3,19,11)
mask=np.unpackbits(np.array(region['BlockStates'],dtype='<u8').view('u1'),bitorder='little')[::2][:627].reshape(19,11,3)
def panel(x,y,z,p,sides,post):
    key='panel_'+'_'.join(sides)
    palette[key]='iron_bars['+','.join(k+'=true' for k in sides)+']'
    for level in range(y,y+3):
        put(p,x,level,z,'post' if level==y or post else key)
END=274
B=43
dirs=[(1,0,'east'),(-1,0,'west'),(0,1,'south'),(0,-1,'north')]
near=[(u,v) for u in (-1,0,1) for v in (-1,0,1) if u or v]
roads={}
span={}
paths=[]
def grade(z):return max(0,10-max(0,abs(z)-78)//8)
def shift(a):
    # Ease the collector inward after the direct ramp has joined it.
    t=min(1,max(0,(a-196)/32))
    return round(6*t*t*(3-2*t))
for vertical in (False,True):
    for i in range(-END,END+1):
        a=abs(i)
        h=grade(i) if vertical else 0
        p='A99' if vertical else 'A94'
        layer=span if vertical and a<B else roads
        if layer is span:p='Flyover'
        for j in range(-32,33):
            r=abs(j)
            x,z=(j,i) if vertical else (i,j)
            # Separate inner and outer tracks until the direct ramp branches.
            drop=min(6,max(0,(a-220)//4))
            width=26 if a<187 else 32-shift(a)-drop-round(4*min(1,max(0,(a-249)/18)))
            if r>width:continue
            m='road'
            if r==17 and a==196:m='edge'
            elif r<3 or (r==17 and a<197):m='earth'
            elif r==3 or (r in (16,18) and a<197):m='edge'
            elif r==4 or (r==8 and i%8<4):m='stripe'
            elif r==12 and (a<227 or a>=271 or a%8<4):m='stripe'
            elif r==19-shift(a) and a<219:m='stripe'
            elif 219<=a<227 and r==14-(a-219)//4:m='stripe'
            elif 178<=a<236 and r==25-shift(a)-drop and (a<186 or a%8<4):m='stripe'
            elif 263<=a<272 and r==15-(a-263)//3:m='stripe'
            layer[x,z]=(h,p,m)
# Rasterize at sub-block spacing. Assign each pixel to the nearest station.
for sx in (-1,1):
    for sz in (-1,1):
        for loop in (True,False):
            if loop:
                line=[(62+40*math.sin(t),62-40*math.cos(t)) for t in np.linspace(0,1.5*math.pi,801)]
                line=[(x,z,round(10*min(1,max(0,(i-100)/600)))) for i,(x,z) in enumerate(line)]
            else:
                pts=cubic([(28,194),(28,157),(73,141),(106,106),(141,73),(157,28),(194,28)])
                line=[(x,z,0) for x,_,z in pts]
            pts={}
            p='Loops' if loop else 'Direct'
            for i,(x,z,h) in enumerate(line):
                for u in range(round(x)-4,round(x)+5):
                    for v in range(round(z)-4,round(z)+5):
                        d=(u-x)**2+(v-z)**2
                        if d<=20.25 and d<pts.get((u,v),(99,))[0]:pts[u,v]=(d,h)
            paths.append([(sx*round(x),h,sz*round(z)) for x,z,h in line])
            for (u,v),(d,h) in pts.items():
                k=sx*u,sz*v
                if k in roads:
                    old=roads[k]
                    assert abs(old[0]-h)<=1,(k,old,h)
                    if old[1] in ('A94','A99'):continue
                roads[k]=(h,p,'road')
# Outline the union, leaving the motorway ends and deck joints open.
def seam(x,z,u,v):
    return abs(x+u)>END or abs(z+v)>END or (abs(x)<=30 and abs(z) in (B,B-1) and {abs(z),abs(z+v)}=={B,B-1})
fence={}
wall={}
soil=set()
tops={}
for layer in (roads,span):
    outside={k for k in layer if any((k[0]+u,k[1]+v) not in layer and not seam(*k,u,v) for u,v in near)}
    env=layer.copy()
    for _ in range(3):
        for (x,z),data in list(env.items()):
            for u,v in near:
                if not seam(x,z,u,v):env.setdefault((x+u,z+v),data)
    for (x,z),(h,p,m) in env.items():
        k=x,z
        if k not in layer:m='earth'
        elif k in outside:m='edge'
        elif m=='road' and any((x+u,z+v) in outside for u,v in near):
            a,r=sorted((abs(x),abs(z)),reverse=True)
            if a<263 or r>25:m='stripe'
        if layer is span and m=='earth':m='deck'
        put(p,x,h-1,z,'deck' if layer is span else 'base')
        put(p,x,h,z,m)
        if m=='edge':
            wall[x,h+1,z]=p
            for u,v,d in dirs:
                if layer.get((x-u,z-v),(0,0,''))[2] in ('stripe','road'):
                    put(p,x,h,z,'curb_'+d)
                    break
        if any((x+u,z+v) not in env and not seam(x,z,u,v) for u,v in near):fence[x,h,z]=p
        if layer is roads:tops[k]=h
# A one-block lining under each tread, open interior.
bank=dict(tops)
for h in range(10,0,-1):
    for (x,z),level in list(bank.items()):
        if level!=h:continue
        for u,v in near:
            k=x+u,z+v
            if k not in tops:bank[k]=max(h-1,bank.get(k,-1))
for (x,z),h in bank.items():
    if (x,z) not in tops:
        put('Banks',x,h,z,'earth')
        put('Banks',x,h-1,z,'base')
    if h>1:soil.add((x,-1,z))
# Close the two deck ends against the stepped slope.
for sign in (-1,1):
    for x in range(-29,30):
        z=sign*(B-1)
        assert cells[x,9,z][1]=='earth'
        put('Flyover',x,9,z,'deck')
        put('Flyover',x,8,z,'deck')
# Four H frames per bearing row using the original Autobahn section.
for x in range(-29,30):
    for z in range(1-B,B):
        if abs(x) in (29,28,1) and abs(z)!=B-1:
            m='lip_'+('east' if x<0 else 'west') if abs(x)==29 and abs(z) not in (0,1,30,31,32) else 'deck'
            put('Flyover',x,8,z,m)
for station in (-31,0,31):
    for center in (-22,-8,8,22):
        for y in range(0,9):
            for i,j in np.argwhere(mask[18 if y==8 else 0]):
                x,z=center+int(i)-5,station+int(j)-1
                if y==0 and station==0:continue
                put('Flyover',x,y,z,'deck' if y>1 else 'base')
                if y==0:put('Flyover',x,-1,z,'base')
        for x in range(center-5,center+6):put('Flyover',x,8,station,'deck')
# Connect grade changes in walls and distribute single posts along fence runs.
def neighbors(net,x,y,z):
    return [(d,(x+u,y+w,z+v)) for u,v,d in dirs for w in (0,1,-1) if (x+u,y+w,z+v) in net]
for (x,y,z),p in list(wall.items()):
    if any(k[1]>y for d,k in neighbors(wall,x,y,z)):wall[x,y+1,z]=p
for (x,y,z),p in wall.items():
    sides=[d for u,v,d in dirs if (x+u,y,z+v) in wall]
    key='rail_'+'_'.join(sides)
    up=set(sides) not in ({'east','west'},{'north','south'})
    palette[key]='stone_brick_wall['+','.join([d+'=low' for d in sides]+['up='+str(up).lower()])+']'
    put(p,x,y,z,key)
posts=set()
covered=set()
for k in sorted(fence):
    if k in covered:continue
    posts.add(k)
    layer={k}
    for _ in range(8):
        covered.update(layer)
        layer={b for a in layer for d,b in neighbors(fence,*a) if b not in covered}
for k,p in fence.items():
    panel(*k,p,[d for d,b in neighbors(fence,*k)],k in posts)
from lighting import illuminate
illuminate(cells,soil,near)
for path in paths:
    for x,y,z in path:
        assert abs(roads[x,z][0]-y)<=1
        y=roads[x,z][0]
        assert cells[x,y,z][1]=='road' and (x,y+1,z) not in cells,(x,y,z,cells.get((x,y,z)))
for i in range(-END,END+1):
    for j in (-10,-6,6,10):
        for x,y,z in ((i,0,j),(j,grade(i),i)):
            assert cells[x,y,z][1]=='road' and all((x,y+h,z) not in cells for h in range(1,8)),(x,y,z)
colors=dict(road='#414954',stripe='#fffde7',earth='#946643',base='#727278',deck='#afb4b4',light='#ffd672',post='#dde1dc')
def preview(group=None):
    im=Image.new('RGB',(2*END+1,2*END+1),'#172431')
    for (x,y,z),(p,m) in sorted(cells.items(),key=lambda item:item[0][1]):
        if not group or group==p:im.putpixel((x+END,z+END),ImageColor.getrgb(colors.get(m,'#a4b3bc')))
    return im
from PIL import ImageColor
preview().save(D/'plan.png')
def export(name,parts):
    lines=['pave = block_state_input name="Pavement" block=minecraft:'+palette['road'],'paint = block_state_input name="Markings" block=minecraft:'+palette['stripe']]
    prev=''
    if len(parts)>1:parts=['Kreuz']
    for part in parts:
        rows=collections.defaultdict(list)
        for (x,y,z),(group,m) in cells.items():
            if group==part or part=='Kreuz':rows[m,y,z].append(x)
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
export('MuenchenOst',parts)
for p in parts:
    export('MuenchenOst_'+p,[p])
    preview(p).save(D/'stage'/(p+'.png'))
print(len(cells),collections.Counter(p for p,m in cells.values()))





