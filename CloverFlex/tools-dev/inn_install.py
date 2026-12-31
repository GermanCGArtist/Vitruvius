from dump import *
from PIL import Image
import uuid
links=json.loads((root/'installed.json').read_bytes())
original=Path(links[1])
S=original.parents[2]
session=S.parent/'vitruvius/config/editor-session.json'
raw=session.read_bytes()
settings=json.loads(raw)
project=json.loads(original.read_bytes())
world=settings['worlds'][project['world']]
assert str(original.parent) in world['open']
out=original.parent.parent/'Inntal Flex'
pos=[-2240,56,-690]
asset=root/'release/InntalFlex.lasm'
a=json.loads(asset.read_bytes())
uid=a['asset']['id']
params=(root/'release/inn_params.json').read_bytes()
node=dict(id=str(uuid.uuid4()),type='assembly',name='InntalFlex',hidden=False,transform=dict(pos=pos,rot=0,mirror='none'),front=1,mods=[],source=dict(type='link',path=asset.name),paramOverrides=json.loads(params))
project.update(id=str(uuid.uuid4()),name=out.name,hidden=False,origin=pos,nodes=[node])
preview=root/'release/inn_preview.png'
img=Image.open(root/'stage/inn_scene.png')
img.thumbnail((400,400))
img.save(preview)
library=S/'Vitruvius Assets'/uid
files={out/asset.name:asset.read_bytes(),out/'project.vproj':json.dumps(project,indent=2).encode(),library/'asset.lasm':asset.read_bytes(),library/'preview.png':preview.read_bytes()}
for base in [S,root.parent]:
 for src in [asset,root/'highway/InntalFlex.vgs']:
    files[base/'highway'/src.name]=src.read_bytes()
assert not out.exists() and not library.exists() and not any(p.exists() for p in files)
world['open'].append(str(out))
print(project['world'],out,pos,run('eval',asset))
if '--install' in sys.argv:
 backup=root/'backup'/('inn-'+project['id'])
 backup.mkdir()
 (backup/'editor-session.json').write_bytes(raw)
 for dst,data in files.items():
    dst.parent.mkdir(exist_ok=True,parents=True)
    with dst.open('xb') as f:f.write(data)
    assert dst.read_bytes()==data
 assert session.read_bytes()==raw
 tmp=session.with_suffix('.inn.tmp')
 with tmp.open('xb') as f:f.write(json.dumps(settings,indent=2).encode())
 tmp.replace(session)
 assert json.loads(session.read_bytes())==settings
 (root/'release/installed_inntal.json').write_text(json.dumps(list(map(str,files)),indent=2))
 print('linked',len(files),backup)
