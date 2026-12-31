from pathlib import Path
import ast,re,collections
D=Path('HighFive')
def read(f):
    out={}
    for spans,m in re.findall(r'for x,y,z,u,v in (.*):\n    geo.fill\(x,y,z,u,y,v,(.*)\)',f.read_text()):
        for x,y,z,u,v in ast.literal_eval(spans):
            for i in range(x,u+1):
                for j in range(z,v+1):
                    assert (i,y,j) not in out
                    out[i,y,j]=m.split('[')[0].split(':')[-1].strip('"')
    return out
c=read(D/'highway/HighFive.vgs')
union={}
for f in (D/'highway').glob('HighFive_*.vgs'):
    a=read(f)
    assert a.keys().isdisjoint(union)
    union.update(a)
assert c==union
print('Component match',len(c))

for i in range(-298,299):
    for j in (-25,-19,19,25):
        for x,y,z in [(i,10,j),(j,0,i)]:
            assert c[x,y,z]=='asphalt' and all((x,y+h,z) not in c for h in range(1,8)),(x,y,z)
print('Both straight carriageways clear')
for (x,y,z),m in c.items():
    if m=='asphalt':
        assert all((x,y+h,z) not in c for h in range(1,8)),(x,y,z)
print('All asphalt clear')
for mat in ['iron_bars','stone_brick_wall']:
    ends=[]
    for (x,y,z),m in c.items():
        if m!=mat or max(abs(x),abs(z))>=298:continue
        n=sum(any(c.get((x+u,y+w,z+v)) in (m,'smooth_sandstone') for w in (-1,0,1)) for u,v in [(1,0),(0,1),(-1,0),(0,-1)])
        if n<2:ends.append((x,y,z))
    print(mat,len(ends),ends[:30])




