from dump import *
for name in ['seeded','four','edit','small']:
 t=(root/('highway/CloverFlex.vgs' if name=='default' else 'stage/'+name+'.vgs')).read_text()
 t=re.sub('top_draft = .*','top_draft = number integer=true value=1',t)
 p=root/'stage'/'audit.vgs'
 p.write_text(t)
 print(name,run('run',p,'--out',p.with_suffix('.lasm'),'--eval'),flush=True)
 dump('audit',p.with_suffix('.lasm'))
 d={}
 for l in (root/'stage/audit.txt').read_text().splitlines():
    x,y,z=map(int,l.split()[:3])
    d.setdefault((x,z,y==10 and abs(x)<=34 and abs(z)<53),[]).append(y)
 bad=[(k,v) for k,v in d.items() if len(v)>1]
 print(len(bad),bad[:8],flush=True)

