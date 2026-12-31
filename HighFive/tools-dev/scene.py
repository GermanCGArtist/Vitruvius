import os,json,uuid,shutil
from pathlib import Path
s=Path(os.environ['APPDATA'])/'ModrinthApp/profiles/Bestes_projekt_1.26.3/liskov/local/schematics/Projects'
data=json.loads((s/'Inntal validation/project.vproj').read_bytes())
out=s/'Dallas High Five'
pos=[-990,108,-1370]
node=data['nodes'][0]
node.update(id=str(uuid.uuid4()),name=out.name,source=dict(type='link',path='HighFive.lasm'))
node['transform']['pos']=pos
data.update(id=str(uuid.uuid4()),name=out.name,origin=pos,nodes=[node],hidden=False)
out.mkdir()
shutil.copy2('HighFive/highway/HighFive.lasm',out/'HighFive.lasm')
(out/'project.vproj').write_text(json.dumps(data,indent=2),encoding='utf8')
print(ascii(out.name))
