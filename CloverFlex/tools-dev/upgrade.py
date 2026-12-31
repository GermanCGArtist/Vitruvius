from verify import *
import time
files=list(map(Path,json.loads((root/'installed.json').read_bytes())))
old=json.loads(files[2].read_bytes())
assert files[2].read_bytes()==files[0].read_bytes()
for i in ([] if "--linked-only" in sys.argv else [4,6]):assert files[i].read_bytes()==files[i+1].read_bytes()
p=root/'highway/CloverFlex.lasm'
s=p.read_text(encoding='utf8')
def inputs(obj):
 return {n['name']:n['id'] for n in obj['graph']['nodes'] if n['op'] in ['NUMBER_INPUT','CURVE_INPUT']}
old_ins=inputs(old)
new=inputs(json.loads(s))
for name,id in old_ins.items():
 assert name in new, f"Missing legacy input {name}"
 s=s.replace(new[name],id)
obj=json.loads(s)
final_ins=inputs(obj)
for name,id in old_ins.items():
 assert final_ins[name]==id, f"UUID changed for legacy input {name}"
obj.update(name=old['name'],asset=dict(old['asset'],controls=list(final_ins.values()),revision=int(time.time()*1000)))
f=root/'release/earthworks.lasm'
f.write_text(json.dumps(obj,indent=2),encoding='utf8')
print(run('eval',f))
if '--install' in sys.argv:
 backup=root/'backup'/str(time.time_ns())
 backup.mkdir(parents=True)
 updates={0:f.read_bytes(),2:f.read_bytes(),4:s.encode(),5:s.encode(),6:p.with_suffix('.vgs').read_bytes(),7:p.with_suffix('.vgs').read_bytes()}
 if "--linked-only" in sys.argv: updates={i:updates[i] for i in [0,2]}
 for i in updates:(backup/str(i)).write_bytes(files[i].read_bytes())
 for i,data in updates.items():
    files[i].write_bytes(data)
    assert files[i].read_bytes()==data
 print(backup)
