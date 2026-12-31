import os,json,time,uuid,shutil,sys
from pathlib import Path
D=Path(__file__).resolve().parents[1]
repo=D.parent
S=Path(os.environ['APPDATA'])/'ModrinthApp/profiles/Bestes_projekt_1.26.3/liskov/local/schematics'
V=S/'Vitruvius Assets'
B=repo/'.inn-backup'
out=D/'release'
out.mkdir(exist_ok=True)
files={}
for p in (D/'highway').glob('*.lasm'):
    obj=json.loads(p.read_bytes())
    nodes=obj['graph']['nodes']
    if p.stem.startswith('highway_'):
        name=p.stem.replace('_',' ').title().replace('Hda','HDA')
        old=next(f for f in B.glob('*/asset.lasm') if json.loads(f.read_bytes())['name']==name)
        a=json.loads(old.read_bytes())
        meta=a['asset']
        oldnodes={(n['op'],n['name']):n['id'] for n in a['graph']['nodes']}
        remap={n['id']:oldnodes[n['op'],n['name']] for n in nodes if (n['op'],n['name']) in oldnodes}
        raw=json.dumps(obj)
        for k,v in remap.items():raw=raw.replace(k,v)
        obj=json.loads(raw)
        assert set(meta['controls'])<=set(remap.values())
        assert (V/old.parent.name/'asset.lasm').read_bytes()==old.read_bytes()
    else:
        name=p.stem.replace('Inntal','Dreieck Inntal').replace('_',' ')
        meta=dict(id=str(uuid.uuid5(uuid.NAMESPACE_URL,'vitruvius/inn/'+name)),revision=0,server=False,controls=[n['id'] for n in nodes if n['op']=='BLOCK_STATE_INPUT'])
        assert not (V/meta['id']).exists()
    meta['revision']=max(meta['revision']+1,int(time.time()*1000))
    obj.update(name=name,asset=meta)
    d=out/meta['id']
    d.mkdir(exist_ok=True)
    file=d/'asset.lasm'
    file.write_text(json.dumps(obj,indent=2),encoding='utf8')
    files[V/meta['id']/'asset.lasm']=file
    for src in [p,p.with_suffix('.vgs')]:
        files[S/'highway'/src.name]=src
        files[repo/'highway'/src.name]=src
for n in ('sweep.py','highway_assets.py'):
    files[repo/'tools-dev'/n]=D/'tools-dev'/n
if '--install' in sys.argv:
    backup=B/'before-install'
    backup.mkdir()
    original={}
    for dst,src in files.items():
        if dst.exists():
            target=backup/('profile' if S in dst.parents else 'repo')/dst.relative_to(S if S in dst.parents else repo)
            target.parent.mkdir(exist_ok=True,parents=True)
            shutil.copy2(dst,target)
            assert target.read_bytes()==dst.read_bytes()
            original[dst]=target
        else: assert dst.name.startswith('Inntal') or dst.name in ('sweep.py','asset.lasm')
    done=[]
    try:
        for dst,src in files.items():
            dst.parent.mkdir(exist_ok=True,parents=True)
            temp=dst.with_suffix('.inn-tmp')
            assert not temp.exists()
            shutil.copy2(src,temp)
            os.replace(temp,dst)
            done.append(dst)
            assert dst.read_bytes()==src.read_bytes()
    except Exception:
        for dst in done:
            if dst in original:shutil.copy2(original[dst],dst)
            elif dst.read_bytes()==files[dst].read_bytes():dst.unlink()
        raise
    (D/'installed.json').write_text(json.dumps([str(d) for d in files],indent=2))
    print('Installed and verified',len(done))
else:print('Prepared',len(files))
