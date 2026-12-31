from dump import *
from collections import Counter
def check(name,depth=7):
 p=root/'stage'/(name+'.txt')
 expected=set()
 blocks={}
 for line in p.read_text().splitlines():
    x,y,z,m=line.split()
    blocks[int(x),int(y),int(z)]=m.split('[')[0].split(':')[-1]
 floors={}
 tops={}
 for (x,y,z),m in blocks.items():
    if m!='torch':floors[x,z]=min(floors.get((x,z),y),y)
    if m in ('basalt','white_concrete_powder'):
        tops[x,z]=max(tops.get((x,z),y),y)
        for i in range(1,depth+1):
            assert blocks.get((x,y+i,z)) in [None,'torch'],(x,y+i,z)
 for (x,z),y in floors.items():
    top=tops.get((x,z),7)
    if y<=min(top,7):expected.add(('DIG',x,y,z,min(top,7)+1))
    if (x,z) in tops:expected.add(('CLEAR',x,top+1,z,max(top+depth,7)+1))
 cuts={}
 counts=Counter()
 for l in Path(str(p)+'.regions').read_text().splitlines():
    role=re.search('"role":"(.*?)"',l)[1]
    counts[role]+=1
    x,y,z,X,Y,Z=map(int,re.findall(r'[xyz]=(-?\d+)',l))
    for u in range(x,X):
        for v in range(z,Z):
            span=(role,u,y,v,Y)
            if span in expected:
                expected.remove(span)
            else:
                assert role=="DIG" and Y==8 and 1<=y<=7 and floors.get((u,v),99)>=8 and (u,v) not in cuts,span
                cuts[u,v]=y
 if name in ("default","seeded"):
    assert [cuts.get((0,z)) for z in range(34,42)]==[1,1,2,3,4,5,6,7],[(z,cuts.get((0,z))) for z in range(30,46)]
    assert (0,42) not in cuts
    assert not any((0,z) in cuts for z in range(43,47))
 print("terrain-only columns",len(cuts))
 assert not expected,len(expected)
 print(name,counts,flush=True)
if __name__=='__main__':
 check('default')
 from controls import presets
 from cases import case
 case('seeded',[3,2],presets())
 check('seeded')
 case('four',[4,2],presets())
 check('four')
 for label,key,n in [('off','earthworks',0),('draft','draft',1),('low','clearance',4)]:
    t=(root/'highway/CloverFlex.vgs').read_text()
    p=root/'stage'/(label+'.vgs')
    p.write_text(re.sub('top_'+key+' = .*',f'top_{key} = number integer=true value={n}',t))
    result=run('run',p,'--out',p.with_suffix('.lasm'),'--eval')
    print(label,result,flush=True)
    if label=='off':assert 'regions=' not in result or 'regions=0' in result
    else:
        dump(label,p.with_suffix('.lasm'))
        check(label,4 if label=='low' else 7)



