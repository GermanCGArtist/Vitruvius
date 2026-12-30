from bridge_check import *
def check(depth):
    name='depth'+str(depth)
    p=root/'stage'/(name+'.vgs')
    src=(root/'highway/CloverFlex.vgs').read_text(encoding='utf8')
    p.write_text(re.sub('top_cutheight = .*','top_cutheight = number integer=true value='+str(depth),src),encoding='utf8')
    print(run('run',p,'--out',p.with_suffix('.lasm'),'--eval'))
    dump(name,p.with_suffix('.lasm'))
    if depth==7:verify_bridge(name,0)
    coverage={}
    for l in p.with_suffix('.txt.regions').read_text().splitlines():
        x,y,z,X,Y,Z=map(int,re.findall(r'[xyz]=(-?\d+)',l))
        for a,b in [(0,8),(272,8),(8,270),(272,41)]:
            if x<=a<X and z<=b<Z:
                coverage.setdefault((a,b),set()).update(range(y,Y))
    for k in [(0,8),(272,8),(8,270)]:
        assert set(range(1,depth+1))<=coverage[k],k
    assert ((272,41) in coverage)==(depth>=12)
    print(depth,'passed')
for d in [7,12,32]:check(d)
