from pathlib import Path
from PIL import Image,ImageDraw,ImageFont
import json,ast,re
root=Path('Inntal')
for f in (root/'release').glob('*/asset.lasm'):
    name=json.loads(f.read_bytes())['name']
    if not name.startswith('Dreieck'):continue
    part=name.split()[2:] or ['Full']
    path=root/'highway'/('Inntal'+('' if part==['Full'] else '_'+part[0])+'.vgs')
    colors=dict(asphalt='#465465',white='#ffffff',grass_block='#86b763',polished_andesite_wall='#9fb7cb',smooth_stone='#c3ced4',stone_bricks='#384955',dirt='#856e58',polished_andesite='#96a0a9')
    blocks=[]
    for spans,m in re.findall(r'for x,y,z,u,v in (.*):\n    geo.fill\(x,y,z,u,y,v,(.*)\)',path.read_text()):
        color=colors.get(m.strip('"').split(':')[-1].split('[')[0],'#c4cbd2')
        for x,y,z,u,v in ast.literal_eval(spans):blocks.append((y,x,z,u,v,color))
    im=Image.new('RGB',(960,672),'#162533')
    draw=ImageDraw.Draw(im)
    for y,x,z,u,v,c in sorted(blocks):draw.rectangle((x+506,z+180,u+506,v+180),fill=c)
    box=Image.new('RGB',(512,512),'#162533')
    if part!=['Full']:
        bg=Image.new('RGB',im.size,'#162533')
        from PIL import ImageChops
        im=im.crop(ImageChops.difference(im,bg).getbbox())
    im.thumbnail((468,380))
    if max(im.size)<370:
        scale=min(468/im.width,380/im.height)
        im=im.resize((int(scale*im.width),int(scale*im.height)),Image.Resampling.NEAREST)
    box.paste(im,((512-im.width)//2,(420-im.height)//2))
    draw=ImageDraw.Draw(box)
    draw.text((25,424),part[0].upper(),fill='#faf7ec',font=ImageFont.truetype('arialbd.ttf',54))
    draw.line((26,410,482,410),fill='#82b99a',width=4)
    box.save(f.with_name('preview.png'))
