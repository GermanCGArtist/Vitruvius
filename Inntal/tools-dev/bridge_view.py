# Orthographic inspection render from generated cells, looking down the carriageway.
from inntal import *
from PIL import ImageColor
im=Image.new('RGB',(2800,1350),'#e1e9ed')
draw=ImageDraw.Draw(im)
def project(x,y,z):
    return (1400+22*(z-.48*x),845-29*y+4*(x+.48*z))
def box(x,y,z,w,h,d,c):
    def face(pts,k):
        draw.polygon([project(*pt) for pt in pts],fill=tuple(int(a*k) for a in c),outline=tuple(int(a*k*.85) for a in c))
    X,Y,Z=x+w,y+h,z+d
    face([(X,y,z),(X,Y,z),(X,Y,Z),(X,y,Z)],.82)
    face([(x,y,Z),(x,Y,Z),(X,Y,Z),(X,y,Z)],.67)
    face([(x,Y,z),(X,Y,z),(X,Y,Z),(x,Y,Z)],1)
for (x,y,z),(p,m) in sorted(cells.items(),key=lambda i:i[0][0]+.48*i[0][2]+.22*i[0][1]):
    if abs(x)>37 or abs(z)>49:continue
    c=ImageColor.getrgb(colors[m])
    if m.startswith('panel_'):
        for h in (0,.86):box(x,y+h,z,1,.12,1,(119,132,143))
        box(x+.4,y,z+.4,.18,1,.18,(85,96,109))
    elif m.startswith('rail'):box(x,y,z+.15,1,.8,.7,(113,120,128))
    elif m=='light':box(x+.4,y,z+.4,.2,.6,.2,(255,205,98))
    else:box(x,y,z,1,1,1,c)
im.resize((1400,675),Image.Resampling.LANCZOS).save(D/'bridge.png')
im.resize((560,270),Image.Resampling.LANCZOS).save(D/'stage/bridge-small.png')
