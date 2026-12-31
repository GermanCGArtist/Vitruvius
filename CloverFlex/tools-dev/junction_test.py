from cases import *
from controls import presets
for name,sign in [('moved',1),('inverse',-1)]:
 t=(root/'highway/CloverFlex.vgs').read_text()
 for k,pts in presets().items():
    t=re.sub('top_'+k+' = .*','top_'+k+' = curve curvePoints='+json.dumps(pts,separators=(',',':'))+' curveSmooth=true',t)
 for k in re.findall(r'^top_((?:loop|direct)[ns][ew]a9[49]) =',t,re.M):
    n=sign*(1 if k.endswith('4') else -1)*(1 if 'n' in k else -1)*(1 if 'w' in k else -1)
    n=n*12 if k.startswith('direct') else (6 if n>0 else -10)
    t=re.sub('top_'+k+' = .*',f'top_{k} = number integer=true value={n}',t)
 p=root/'stage'/(name+'.vgs')
 p.write_text(t)
 print(name,run('run',p,'--out',p.with_suffix('.lasm'),'--eval'),flush=True)
 dump(name,p.with_suffix('.lasm'))
 subprocess.run([sys.executable,str(root/'tools-dev/light_check.py'),name],check=True)
