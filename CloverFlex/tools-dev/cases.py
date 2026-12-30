from dump import *
def case(name,lanes,edits):
 t=(root/'highway/CloverFlex.vgs').read_text()
 for key,n in zip(['lower','upper'],lanes):
    t=re.sub('top_'+key+' = .*',f'top_{key} = number integer=true value={n}',t)
 for k,pts in edits.items():
    t=re.sub('top_'+k+' = .*','top_'+k+' = curve curvePoints='+json.dumps(pts,separators=(',',':'))+' curveSmooth=true',t)
 p=root/'stage'/(name+'.vgs')
 p.write_text(t)
 print(name,run('run',p,'--out',p.with_suffix('.lasm'),'--eval'),flush=True)
 dump(name,p.with_suffix('.lasm'))
if __name__=='__main__':
 case('bent',[3,2],{'A94':[[-274,0,20],[-193,0,0],[193,0,0],[274,0,-12]],'Direct_SE':[[37,0,165],[76,0,144],[118,0,118],[144,0,76],[168,0,37]],'Loop_NW':[[-82,0,-31],[-105,0,-66],[-64,0,-109],[-28,0,-83]]})
 case('wide',[4,3],{})
 case('original',[2,2],{})
