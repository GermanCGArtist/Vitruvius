from dump import *
def mixed(depth,threshold=17,deep=25,lanes=2,viaduct=0,pierdepth=8,pierspan=24):
 src=(root/'highway/CloverFlex.vgs').read_text()
 for k,v in dict(viaduct=viaduct,pierdepth=pierdepth,pierspan=pierspan,lower=lanes,upper=2,cutheight=depth,tunneldepth=threshold,deepdepth=deep).items():
    src=re.sub('top_'+k+' = .*',f'top_{k} = number integer=true value={v}',src)
 p=root/'stage'/f'mixed{depth}_{deep}_{lanes}.vgs'
 if viaduct:p=p.with_name(f'viaduct{lanes}_{pierdepth}_{pierspan}.vgs')
 p.write_text(src)
 print(run('run',p,'--out',p.with_suffix('.lasm'),'--eval'))
 dump(p.stem,p.with_suffix('.lasm'))
if __name__=='__main__':mixed(17)
