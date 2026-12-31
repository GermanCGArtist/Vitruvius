import json,uuid,shutil,os
from pathlib import Path
s=Path(os.environ['APPDATA'])/'ModrinthApp/profiles/Bestes_projekt_1.26.3/liskov/local/schematics/Projects'
data=json.loads((s/'Inntal QA/project.vproj').read_bytes())
assert not data['nodes']
out=s/'Inntal validation'
out.mkdir()
data.update(id=str(uuid.uuid4()),name=out.name)
for f,xyz in [('highway/Inntal',[-414,108,-690]),('stage/QA_curve',[-360,108,-450])]:
    p=Path('Inntal')/(f+'.lasm')
    shutil.copy2(p,out/p.name)
    data['nodes'].append(dict(id=str(uuid.uuid4()),type='assembly',name=p.stem,hidden=False,transform=dict(pos=xyz,rot=0,mirror='none'),front=1,mods=[],source=dict(type='link',path=p.name)))
(out/'project.vproj').write_text(json.dumps(data,indent=2))
print(out)

