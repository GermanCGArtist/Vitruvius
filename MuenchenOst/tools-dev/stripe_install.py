import os,json,time,uuid,sys
from pathlib import Path
from PIL import Image,ImageDraw,ImageFont
from verify import run
D=Path(__file__).resolve().parents[1]
S=Path(os.environ['APPDATA'])/'ModrinthApp/profiles/Bestes_projekt_1.26.3/liskov/local/schematics'
V=S/'Vitruvius Assets'
files={}
for p in (D/'highway').glob('*.lasm'):
    obj=json.loads(p.read_bytes())
    part=p.stem.partition('_')[2]
    name='Kreuz München-Ost'+(' '+part if part else '')
    uid=str(uuid.uuid5(uuid.NAMESPACE_URL,'vitruvius/munich/'+name))
    meta=dict(id=uid,revision=int(time.time()*1000),server=False,controls=[n['id'] for n in obj['graph']['nodes'] if n['op']=='BLOCK_STATE_INPUT'])
    assert len(meta['controls'])==2
    old=json.loads((D.parent/'.inn-backup/before-final-stripe/MuenchenOst/release'/uid/'asset.lasm').read_bytes())
    raw=json.dumps(obj)
    for n in obj['graph']['nodes']:
        match=next(b for b in old['graph']['nodes'] if (n['op'],n['name'])==(b['op'],b['name']))
        raw=raw.replace(n['id'],match['id'])
    obj=json.loads(raw)
    meta['controls']=old['asset']['controls']
    obj.update(name=name,asset=meta)
    d=D/'release'/uid
    d.mkdir(exist_ok=True,parents=True)
    file=d/'asset.lasm'
    file.write_text(json.dumps(obj,indent=2),encoding='utf8')
    im=Image.open(D/'stage'/(part+'.png') if part else D/'plan.png')
    im.thumbnail((400,400))
    thumb=Image.new('RGB',(512,512),'#172431')
    thumb.paste(im,((512-im.width)//2,10))
    draw=ImageDraw.Draw(thumb)
    draw.line((28,421,484,421),fill='#82b99a',width=4)
    draw.text((28,435),part.upper() or 'MÜNCHEN-OST',fill='white',font=ImageFont.truetype('arialbd.ttf',44))
    thumb.save(d/'preview.png')
    files[V/uid/'asset.lasm']=file
    files[V/uid/'preview.png']=d/'preview.png'
    for f in (p,p.with_suffix('.vgs')):
        for root in (S,D.parent):files[root/'highway'/f.name]=f
assert len(files)==42

files[S/'Projects/Kreuz München-Ost/MuenchenOst.lasm']=D/'highway/MuenchenOst.lasm'
for dst,src in files.items():
    old=D.parent/'.inn-backup/before-final-stripe/MuenchenOst'/src.relative_to(D)
    assert dst.read_bytes()==old.read_bytes(),dst
if '--install' in sys.argv:
    for dst,src in files.items():
        tmp=dst.with_suffix('.merge-tmp')
        with tmp.open('xb') as f:f.write(src.read_bytes())
        os.replace(tmp,dst)
        assert dst.read_bytes()==src.read_bytes()
print(len(files),'checked')


