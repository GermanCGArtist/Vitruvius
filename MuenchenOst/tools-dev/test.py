from pathlib import Path
import ast,re,collections
D=Path('MuenchenOst')
def read(f):
    out={}
    for spans,m in re.findall(r'for x,y,z,u,v in (.*):\n    geo.fill\(x,y,z,u,y,v,(.*)\)',f.read_text()):
        for x,y,z,u,v in ast.literal_eval(spans):
            for i in range(x,u+1):
                for j in range(z,v+1):
                    assert (i,y,j) not in out
                    out[i,y,j]=m.split('[')[0].split(':')[-1].strip('"')
    return out
c=read(D/'highway/MuenchenOst.vgs')
union={}
for f in (D/'highway').glob('MuenchenOst_*.vgs'):
    a=read(f)
    assert a.keys().isdisjoint(union)
    union.update(a)
assert c==union
print('Component match',len(c))
for i in range(-194,195):
    for j in (-22,22):
        for x,h,z in ((i,0,j),(j,max(0,10-max(0,abs(i)-78)//8),i)):
            assert c[x,h,z]=='asphalt' and all((x,h+y,z) not in c for y in range(1,8)),(x,h,z)
for sign in (-1,1):
    for x in range(-29,30):
        assert all((x,y,42*sign) in c for y in (8,9,10))
print('Collectors and both bridge bearings passed')
for mat in ['iron_bars','stone_brick_wall']:
    ends=[]
    for (x,y,z),m in c.items():
        if m!=mat or max(abs(x),abs(z))>=274:continue
        n=sum(any(c.get((x+u,y+w,z+v)) in (m,'smooth_stone') for w in (-1,0,1)) for u,v in [(1,0),(0,1),(-1,0),(0,-1)])
        if n<2:ends.append((x,y,z))
    print(mat,len(ends),ends[:30])

    assert not ends

# Trace both directions on all arms, beyond the former collector-only test.
for vertical in (False,True):
    for arm in (-1,1):
        for side in (-1,1):
            prev=[22,28]
            for a in range(145,275):
                def at(r,dy=0):
                    x,z=(side*r,arm*a) if vertical else (arm*a,side*r)
                    y=max(0,10-max(0,a-78)//8) if vertical else 0
                    return c.get((x,y+dy,z))
                t=min(1,max(0,(a-196)/32))
                shift=round(6*t*t*(3-2*t))
                drop=min(6,max(0,(a-220)//4))
                inside=22-shift-drop
                outside=inside+6-sum(a>=k for k in (245,247,249,252,256,260))
                if a<194:outside=28
                for n,r in enumerate((inside,outside)):
                    if n and a<184:continue
                    assert abs(r-prev[n])<=1
                    prev[n]=r
                    assert at(r)=='asphalt',(vertical,arm,side,a,r,at(r))
                    for j in (r-1,r,r+1,6,10):
                        assert at(j) in ('asphalt','white'),(a,j)
                        assert all(at(j,k) is None for k in range(1,8)),(a,j)
                if 184<=a<=228:
                    assert outside-inside==6
                    assert at(inside+3)==('white' if a<186 or a%8<4 else 'asphalt'),a
                if a<197:assert at(16,1)==at(18,1)=='stone_brick_wall'
                if a==196:assert at(17,1)=='stone_brick_wall'
                if a>=272:assert at(12)=='white' and at(16,1)=='stone_brick_wall'
            assert prev==[10,10]
print('Checked both lane tracks at all eight collector transitions')

