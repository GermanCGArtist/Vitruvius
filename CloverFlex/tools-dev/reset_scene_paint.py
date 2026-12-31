from verify import *
import time
files=list(map(Path,json.loads((root/'installed.json').read_bytes())))
project=files[1]
original=project.read_bytes()
obj=json.loads(original)
n=next(n for n in obj['nodes'] if n['name']=='CloverFlex' and n['source']['path']=='CloverFlex.lasm')
paint=n['paramOverrides']['__vitruvius_route_paint']
assert paint==json.loads((root/'stage/userpaint.json').read_bytes()),"Scene paint changed, review before resetting"
backup=root/'backup'/('paint-'+str(time.time_ns()))
backup.mkdir(parents=True)
(backup/'project.vproj').write_bytes(original)
paint['spans']={}
paint['revision']+=1
data=json.dumps(obj,indent=2,ensure_ascii=False).encode()
assert project.read_bytes()==original
tmp=project.with_suffix('.vproj.paint-reset.tmp')
with tmp.open('xb') as f:f.write(data)
tmp.replace(project)
assert json.loads(project.read_bytes())==obj
print(backup)
