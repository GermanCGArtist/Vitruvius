from controls import *
from verify import run
from PIL import Image
import os,uuid,time,sys
S=Path(os.environ['APPDATA'])/'ModrinthApp/profiles/Bestes_projekt_1.26.3/liskov/local/schematics'
p=D/'highway/CloverFlex.lasm'
obj=json.loads(p.read_bytes())
ids={n['name']:n['id'] for n in obj['graph']['nodes'] if n['op'] in ('NUMBER_INPUT','CURVE_INPUT')}
assert len(ids)==13
uid=str(uuid.uuid5(uuid.NAMESPACE_URL,'vitruvius/munich/CloverFlex'))
d=D/'release'/uid
d.mkdir(exist_ok=True,parents=True)
obj.update(name='Kreuz M\u00fcnchen-Ost Flex',asset=dict(id=uid,revision=int(time.time()*1000),server=False,controls=list(ids.values())))
f=d/'asset.lasm'
f.write_text(json.dumps(obj,indent=2),encoding='utf8')
im=Image.open(D/'stage/default.png')
im.thumbnail((400,400))
im.save(d/'preview.png')
projects=S/'Projects'
data=json.loads((projects/'Inntal validation/project.vproj').read_bytes())
pos=[-1620,108,-690]
node=data['nodes'][0]
node.update(id=str(uuid.uuid4()),name='CloverFlex',source=dict(type='link',path=p.name),paramOverrides={ids[k]:dict(points=v,closed=False,smooth=True) for k,v in presets().items()})
node['transform']['pos']=pos
data.update(id=str(uuid.uuid4()),name='Muenchen Flex',origin=pos,nodes=[node],hidden=False)
project=d.parent/'project.vproj'
project.write_text(json.dumps(data,indent=2),encoding='utf8')
out=projects/data['name']
files={out/p.name:f,out/project.name:project}
for a in [f,d/'preview.png']:files[S/'Vitruvius Assets'/uid/a.name]=a
for a in [p,p.with_suffix('.vgs')]:
    for base in [S,D.parent]:files[base/'highway'/a.name]=a
for dst in files:assert not dst.exists(),dst
print(run('eval',f))
if '--install' in sys.argv:
    for dst,src in files.items():
        dst.parent.mkdir(exist_ok=True,parents=True)
        with dst.open('xb') as fp:fp.write(src.read_bytes())
        assert dst.read_bytes()==src.read_bytes()
    (D/'installed.json').write_text(json.dumps(list(map(str,files)),indent=2))
    print(len(files),'installed')
