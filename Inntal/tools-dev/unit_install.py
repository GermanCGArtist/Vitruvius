from pathlib import Path
import json,time,os,shutil,sys
D=Path(__file__).resolve().parents[1]
repo=D.parent
S=Path(os.environ['APPDATA'])/'ModrinthApp/profiles/Bestes_projekt_1.26.3/liskov/local/schematics'
B=repo/'.inn-backup/before-unit-slope'
files={}
for old in (B/'Inntal/release').glob('*/asset.lasm'):
    a=json.loads(old.read_bytes())
    if not a['name'].startswith('Dreieck Inntal'):continue
    stem=a['name'].replace('Dreieck ','').replace(' ','_')
    folder=S/'Vitruvius Assets'/old.parent.name
    assert (folder/'asset.lasm').read_bytes()==old.read_bytes(),folder
    src=D/'highway'/(stem+'.lasm')
    obj=json.loads(src.read_bytes())
    ids={(n['op'],n['name']):n['id'] for n in a['graph']['nodes']}
    raw=json.dumps(obj)
    for n in obj['graph']['nodes']:
        raw=raw.replace(n['id'],ids[n['op'],n['name']])
    obj=json.loads(raw)
    obj.update(name=a['name'],asset=a['asset'])
    obj['asset']['revision']=max(int(time.time()*1000),a['asset']['revision']+1)
    target=D/'release'/old.parent.name/'asset.lasm'
    target.write_text(json.dumps(obj,indent=2),encoding='utf8')
    files[folder/'asset.lasm']=target
    files[folder/'preview.png']=target.with_name('preview.png')
    for f in (src,src.with_suffix('.vgs')):
        for d in (S,repo):
            dst=d/'highway'/f.name
            assert dst.read_bytes()==(B/'Inntal/highway'/f.name).read_bytes()
            files[dst]=f
qa=S/'Projects/Inntal validation/Inntal.lasm'
assert qa.read_bytes()==(B/'Inntal/highway/Inntal.lasm').read_bytes()
files[qa]=D/'highway/Inntal.lasm'
assert len(files)==55
if '--install' in sys.argv:
    backups={}
    for dst,src in files.items():
        b=B/('profile' if S in dst.parents else 'repo')/dst.relative_to(S if S in dst.parents else repo)
        b.parent.mkdir(exist_ok=True,parents=True)
        if not b.exists():shutil.copy2(dst,b)
        assert b.read_bytes()==dst.read_bytes()
        backups[dst]=b
    done=[]
    try:
        for dst,src in files.items():
            tmp=dst.with_suffix('.compact-tmp')
            assert not tmp.exists()
            shutil.copy2(src,tmp)
            os.replace(tmp,dst)
            done.append(dst)
            assert src.read_bytes()==dst.read_bytes()
    except Exception:
        for dst in done:shutil.copy2(backups[dst],dst)
        raise
    print('Installed and byte-checked',len(done))
else:print('Staged',len(files))

