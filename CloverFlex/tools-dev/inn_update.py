from dump import *
import time,shutil
files=list(map(Path,json.loads((root/'release/installed_inntal.json').read_bytes())))
f=root/'release/InntalFlex.lasm'
old=files[0].read_bytes()
assert all(files[i].read_bytes()==old for i in [2,4,6])
def ids(a):
 return {n['name']:n['id'] for n in a['graph']['nodes'] if n['op'] in ('NUMBER_INPUT','CURVE_INPUT')}
a=json.loads(old)
b=json.loads(f.read_bytes())
assert a['asset']['id']==b['asset']['id'] and ids(a).keys()<=ids(b).keys()
for p in [f,root/'release/inn_params.json']:
 s=p.read_text()
 for k,v in ids(b).items():s=s.replace(v,ids(a).get(k,v))
 p.write_text(s)
params=json.loads(files[1].read_bytes())['nodes'][0]['paramOverrides']
path=root/'stage/inn_verified.json'
path.write_text(json.dumps(params))
subprocess.run([java,'-Xmx5G','-cp',str(root/'stage')+';'+cp,'Dump',str(f),str(path.with_suffix('.txt')),str(path),'scene','8'],check=True,stdout=subprocess.DEVNULL)
blocks={(int(x),int(y),int(z)):m[10:].split('[')[0] for x,y,z,m in map(str.split,path.with_suffix('.txt').open())}
for side in [-1,1]:
 for z in range(144,180):
  for j in range(4,22):
   assert blocks[side*j,0,z] in ['basalt','white_concrete_powder']
 for z in [-30,0,30]:
  for j in range(2,13):
   assert blocks[side*j,8,z]=='smooth_stone'
  for j in [4,10]:
   for y in range(2,8):assert blocks[side*j,y,z]=='smooth_stone'
assert all(blocks.get((x,y+i,z),'torch')=='torch' for (x,y,z),m in blocks.items() if m in ['basalt','white_concrete_powder'] for i in range(1,5))
print('Passed',len(blocks))
if '--install' in sys.argv:
 backup=root/'backup'/('inn-columns-'+str(time.time_ns()))
 backup.mkdir(parents=True)
 updates={i:(f if i in [0,2,4,6] else root/'highway/InntalFlex.vgs') for i in [0,2,4,6,5,7]}
 for i in updates:shutil.copy2(files[i],backup/(str(i)+files[i].suffix))
 for i,p in updates.items():
  shutil.copyfile(p,files[i])
  assert files[i].read_bytes()==p.read_bytes()
 print(backup)
