from bore_check import *
src=(root/'highway/CloverFlex.vgs').read_text()
for k,v in dict(lower=2,upper=2,cutheight=42).items():
    src=re.sub('top_'+k+' = .*',f'top_{k} = number integer=true value={v}',src)
p=root/'stage/scene_tunnel.vgs'
p.write_text(src)
print(run('run',p,'--out',p.with_suffix('.lasm'),'--eval'))
dump(p.stem,p.with_suffix('.lasm'))
inspect(p.stem)
