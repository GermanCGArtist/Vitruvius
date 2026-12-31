from dump import *
from inn_defs import presets
import uuid,time
p=root/'highway/InntalFlex.lasm'
a=json.loads(p.read_bytes())
ids={n['name']:n['id'] for n in a['graph']['nodes'] if n['op'] in ('NUMBER_INPUT','CURVE_INPUT')}
uid=str(uuid.uuid5(uuid.NAMESPACE_URL,'vitruvius/inntal/InntalFlex'))
a.update(name='Inntaldreieck Flex',asset=dict(id=uid,revision=int(time.time()*1000),server=False,controls=list(ids.values())))
f=root/'release/InntalFlex.lasm'
f.write_text(json.dumps(a,indent=2))
params={ids[k]:dict(points=v,closed=False,smooth=True) for k,v in presets().items()}
(root/'release/inn_params.json').write_text(json.dumps(params))
for test in sys.argv[1:]:
 cfg=json.loads(json.dumps(params))
 if test=='grade':
    data=json.loads((root/'stage/cutting.json').read_text())['__vitruvius_route_paint']
    template=data['spans']['A94.EB'][0]
    data['spans']={'A8.WB':[dict(template,id=str(lo),startOffset=lo,endOffset=hi,value=v,routeId='A8.WB') for lo,hi,v in [(0,39,2),(40,74,1),(75,112,3)]]}
    cfg['__vitruvius_route_paint']=data
    cfg[ids['Embankment_Depth']]=12
 if test=='turn':cfg.update({ids['Railing_Quarter_Turns']:1})
 if test=='lake':cfg.update({ids['Embankment_Depth']:12,ids['Minimum_Pier_Depth']:24})
 if test=='hill':cfg.update({ids['Minimum_Cut_Height']:12})
 if test=='wide':
    cfg.update({ids['A8_Lanes']:3,ids['A93_Lanes']:3,ids['Elevated_Mode']:1,ids['Loop_A8_Join']:7})
    cfg[ids['East']]['points'][5][0]+=8
 if test=='paint':
    data=json.loads((root/'stage/cutting.json').read_text())['__vitruvius_route_paint']
    template=data['spans']['A94.EB'][0]
    data['spans']={k:[dict(template,id=k,startOffset=lo,endOffset=hi,value=v,routeId=k)] for k,lo,hi,v in [('A8.EB',10,95,7),('A8.WB',10,58,6),('A93.SB',30,110,3),('South',30,120,2),('East',35,110,4),('West',30,115,7)]}
    cfg['__vitruvius_route_paint']=data
    cfg[ids['Fallback_Surface_Y']]=12
 path=root/'stage'/('inn_'+test+'.json')
 path.write_text(json.dumps(cfg))
 subprocess.run([java,'-Xmx5G','-cp',str(root/'stage')+';'+cp,'Dump',str(f),str(path.with_suffix('.txt')),str(path),'scene','8'],check=True,stdout=subprocess.DEVNULL)
 subprocess.run([sys.executable,str(root/'tools-dev/inn_inspect.py'),path.stem],check=True)
