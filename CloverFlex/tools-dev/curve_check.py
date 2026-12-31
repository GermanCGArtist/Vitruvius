from dump import *
from controls import presets
def check(depth,threshold,moved=False):
    p=root/'stage'/f'tunnel{depth}_{threshold}.vgs'
    src=(root/'highway/CloverFlex.vgs').read_text()
    for k,v in dict(lower=2,upper=2,cutheight=depth,tunneldepth=threshold).items():
        src=re.sub('top_'+k+' = .*',f'top_{k} = number integer=true value={v}',src)
    for k,pts in presets().items():
        src=re.sub('top_'+k+' = .*','top_'+k+' = curve curvePoints='+json.dumps(pts,separators=(',',':'))+' curveSmooth=true',src)
    if moved:
        p=p.with_name('shifted42')
        for key,val in [('directnwa94',12),('directsea99',-12),('loopnea94',6),('loopswa99',-10)]:
            src=re.sub('top_'+key+' = .*',f'top_{key} = number integer=true value={val}',src)
    p.write_text(src)
    print(run('run',p,'--out',p.with_suffix('.lasm'),'--eval'),flush=True)
    dump(p.stem,p.with_suffix('.lasm'))
    regions=p.with_suffix('.txt.regions').read_text().splitlines()
    b={tuple(map(int,l.split()[:3])):l.split()[3] for l in p.with_suffix('.txt').read_text().splitlines()}
    for v in [True,False]:
        for s in [-1,1]:
            x,z=(7,s*255) if v else (s*255,7)
            assert ((x,8 if depth>=25 else 7,z) in b)==(depth>=threshold)
            assert all((x,y,z) not in b for y in range(2,6))
            assert max(Y-1 for a,h,c,A,Y,C in (map(int,re.findall(r'[xyz]=(-?\d+)',l)) for l in regions) if a<=x<A and c<=z<C)==(8 if depth>=threshold else depth)
    print(depth,threshold,'passed',flush=True)
check(42,17)
from bore_check import inspect
inspect('tunnel42_17')
check(42,17,True)
inspect('shifted42')
