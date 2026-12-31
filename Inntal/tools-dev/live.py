from pathlib import Path
import os,nbtlib,numpy as np,re,ast,math
root=Path(os.environ['APPDATA'])/'ModrinthApp/profiles/Bestes_projekt_1.26.3/liskov/local/schematics/Projects/Inntal validation'
schems=[nbtlib.load(f) for f in (root/'.cache').rglob('*.litematic')]
def count(a):return int(a['Metadata']['TotalBlocks'])
assert sum(count(a) for a in schems if count(a)!=127227)==4121
a=next(a for a in schems if count(a)==127227)
r=next(iter(a['Regions'].values()))
w,h,l=[abs(int(r['Size'][k])) for k in 'xyz']
print(w,h,l,r['Position'])
palette=[str(b['Name']).split(':')[1] for b in r['BlockStatePalette']]
print(palette)
bits=max(2,(len(palette)-1).bit_length())
raw=np.unpackbits(np.array(r['BlockStates'],dtype='<u8').view('u1'),bitorder='little')[:w*h*l*bits].reshape(-1,bits)
grid=(raw @ (1<<np.arange(bits,dtype=np.uint8))).reshape(h,l,w)
text=Path('Inntal/highway/Inntal.vgs').read_text()
expected=np.full(grid.shape,palette.index('air'),dtype=np.uint8)
for spans,m in re.findall(r'for x,y,z,u,v in (.*):\n    geo.fill\(x,y,z,u,y,v,(.*)\)',text):
    mat={'asphalt':'basalt[axis=y]','white':'white_concrete_powder'}.get(m,m.strip('"').split(':')[-1])
    name=mat.split('[')[0]
    props=dict(item.split('=') for item in mat.split('[')[1].rstrip(']').split(',')) if '[' in mat else {}
    choices=[i for i,b in enumerate(r['BlockStatePalette']) if palette[i]==name and dict(b.get('Properties',{}))==props]
    assert len(choices)==1,(mat,choices)
    for x,y,z,u,v in ast.literal_eval(spans):
        expected[y+1,z+123:v+124,x+292:u+293]=choices[0]
print('differences',np.count_nonzero(grid!=expected))
assert np.array_equal(grid,expected)
print('Live Minecraft cache matches all 127227 blocks and air. Ramp groups total 4121 blocks.')








