from inntal import *
from sweep import sweep
from ast import literal_eval
import re
def decode(file):
    text=(H/(file+'.vgs')).read_text()
    out={}
    for spans,m in re.findall(r'for x,y,z,u,v in (.*):\n    geo.fill\(x,y,z,u,y,v,(.*)\)',text):
        for x,y,z,u,v in literal_eval(spans):
            for X in range(x,u+1):
                for Z in range(z,v+1):
                    assert (X,y,Z) not in out
                    out[X,y,Z]=m
    return out
whole=decode('Inntal')
sections={}
for p in parts:
    part=decode('Inntal_'+p)
    assert not sections.keys() & part.keys()
    sections.update(part)
assert sections==whole and whole.keys()==cells.keys()
print('Matched',len(whole),'blocks across all eight components')
for name,line in routes.items():
    line=[(x,next(k for k in (y,y-1,y+1) if cells.get((x,k,z),('',''))[1] in ('road','stripe')),z) for x,y,z in line]
    assert all(abs(a[1]-b[1])<=1 for a,b in zip(line,line[1:]))
    bad=[(x,y,z) for x,y,z in line if cells.get((x,y,z),('',''))[1] not in ('road','stripe') or any((x,y+i,z) in cells for i in range(1,5))]
    print(name,len(line),'stations',len(bad),'blocked',bad[:4])
    assert not bad
for z in (-10,-6,6,10):
    for x in range(X0,X1+1):
        assert cells[x,0,z][1]=='road' and all((x,y,z) not in cells for y in range(1,8))
for x in (-15,-5,5,15):
    for z in range(FORK,FORK+1):assert cells[x,0,z][1]=='road'
for angle in (15,45,90,180,0):
    path=[(i,0,10*math.sin(i/30)) for i in range(200)] if not angle else [(60*math.sin(math.radians(i)),i/20,60*math.cos(math.radians(i))) for i in range(angle+1)]
    frames,mask=sweep(path,5)
    assert all((round(x),round(z)) in mask for x,y,z,dx,dz in frames)
    for x,z in mask:
        if abs(mask[x,z][2])<=3 and 2<mask[x,z][1]<len(frames)-3:
            assert all((x+u,z+v) in mask for u,v in [(1,0),(-1,0),(0,1),(0,-1)])
    print(angle or 'S','curve passed')


for (x,z),(y,p) in rails.items():
    assert any((x+dx,z+dz) in rails for dx,dz,k in directions),(x,y,z)
for sign in (-1,1):
    for x in (-5,5):
        h=[max(y for y in range(10) if cells.get((x,y,sign*z),('',''))==('Banks','earth')) for z in range(ABUT-8,ABUT)]
        assert h==list(range(8)),h
        assert h[0]==0 and h[-1]==7
for x in range(-10,11):
    for z in range(-15,16):
        if abs(z)>=4:assert all(cells.get((x,y,z),('','light'))[1]=='light' for y in range(1,8))
for i in range(FORK,END+1):
    t=min(1,(i-FORK)/60)
    for sign in (-1,1):
        for r in (round(5+t),round(15-5*t)):
            assert cells[sign*r,0,i][1]=='road',(r,i)
print('A93 lanes, guardrail neighbors, seven-block clearance and 1:1 bank toes passed')

for (x,z),(y,p) in list(lower_fences.items())+list(upper_fences.items()):
    layer=lower_fences if y==0 else all_fences
    assert (x,y-1,z) in cells
    assert all(cells[x,k,z][1].startswith(('panel_','post')) for k in (y,y+1,y+2))
    if x not in (X0,X1) and z!=END:
        assert sum((x+u,z+v) in layer and abs(layer[x+u,z+v][0]-y)<=1 for u,v in steps)>=2,(x,y,z)
assert not [(x,z) for (x,y,z),(p,m) in cells.items() if p=='Banks' and m=='earth' and y>0 and clearance.get((x,z),30)<5]
for name,line in routes.items():
    for x,y,z in line:
        for u,v in steps:
            assert any(cells.get((x+u,k,z+v),('',''))[1] in ('stripe','road') for k in (y-1,y,y+1))
print('Checked',len(lower_fences)+len(upper_fences),'perimeter and outer span panels. Only the six motorway boundary ends are open.')

for (x,z),h in heightmap.items():
    if (x,z) in crest:continue
    assert cells[x,h,z]==('Banks','earth'),(x,h,z,cells[x,h,z])
    if abs(x)<=12 and abs(z)<ABUT:
        assert h==abs(z)-(ABUT-8)
    else:
        assert any(heightmap.get((x+u,z+v))==h+1 for u,v in around),(x,h,z)
print('Verified unit rise and run on',len(heightmap)-len(crest),'exposed bank columns')

assert all(cells[k][1]=='base' for k in lining)
for x,y,z in posts:
    assert not any((x+u,y+w,z+v) in posts for u,v in around for w in (-1,0,1))
for x,y,z in walls:
    if x in (X0,X1) or z==END:continue
    assert sum(any((x+u,y+w,z+v) in walls or cells.get((x+u,y+w,z+v),('',''))[1]=='post' for w in (-1,0,1)) for u,v in steps)>=2,(x,y,z)
for z in (-22,0,22):
    for sign in (-1,1):
        assert [x for x in range(1,13) if (sign*x,3,z) in cells]==[1,2,3,10,11,12]
print('Checked brick lining, single posts, rail ends and mirrored pier centers')
for station in (-22,0,22):
    for z in range(station-1,station+2):
        for x in (-12,-1,1,12):
            assert cells[x,8,z]==('Flyover','deck')
from collections import Counter
depth=Counter((x,z) for (x,y,z),(p,m) in cells.items() if p=='Banks' and m!='light')
print('Bank depths',Counter(depth.values()))

for (x,z),n in depth.items():
    if n>2:
        assert n==3 and cells.get((x,0,z))==('Banks','light'),(x,z,n)
for z in range(1-ABUT,FORK):
    assert z in median,z
    h=median[z]
    assert all((0,y,z) in cells for y in (h,h-1))
    if z>1-ABUT:assert abs(h-median[z-1])<=1
for sign in (-1,1):
    for x in range(-12,13):
        z=sign*(ABUT-1)
        assert cells[x,7,z]==('Banks','earth')
        assert all(cells[x,y,z][1]=='deck' for y in (8,9))
print('Continuous median',min(median),max(median),'and 50 seated bearing contacts')
