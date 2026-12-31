from pathlib import Path
from verify import run
import sys
D=Path(__file__).resolve().parent
inn='--inntal' in sys.argv
if inn:import inn_defs
def read(n):
    code=(D/(n+'.py')).read_text().strip()
    return inn_defs.adapt(n,code) if inn else code
curves=['A94','A99']+[k+'_'+q for k in ['Loop','Direct'] for q in ['NW','NE','SW','SE']]
numbers={'lower':('A94_Lanes',3,2,4),'upper':('A99_Lanes',2,2,4)}
junctions={}
for q in ['NW','NE','SW','SE']:
    for kind in ['Direct','Loop']:
        for axis in ['A94','A99']:
            split=(q in ('NE','SW'))==(axis=='A94')
            if kind=='Loop':split=not split
            key=kind.lower()+q.lower()+axis.lower()
            label=kind+'_'+q+'_'+axis+('_Split' if split else '_Merge')
            junctions[key]=(label,0,-12 if kind=='Direct' else -10,12 if kind=='Direct' else 6)
numbers.update(junctions)
numbers.update(viaduct=('Elevated_Mode',1,0,1),pierdepth=('Pier_Depth',8,3,96),pierspan=('Pier_Spacing',24,14,36))
numbers.update(mergegap=('Tunnel_Merge_Distance',16,0,48),deepdepth=('Deep_Tunnel_Depth',25,11,64),tunneldepth=('Tunnel_Depth',17,11,64),trench=('Trench',1,0,1),bench=('Trench_Bench',2,1,6),cutheight=('Fallback_Surface_Y',12,-2,64),earthworks=('Heavymatics',1,0,1),clearance=('Clearance',7,1,7))
if inn:
    numbers.update(canopy=('Tree_Clearance',40,0,96),railturn=('Railing_Quarter_Turns',0,0,3),bankdepth=('Embankment_Depth',0,0,48),piermin=('Minimum_Pier_Depth',0,0,96),cutmin=('Minimum_Cut_Height',0,0,48))
    curves=inn_defs.curves
    guides=inn_defs.presets()
    for k in junctions:del numbers[k]
    junctions={key.lower()+'fork':(key+'_A8_Join',0,-10,10) for key in curves[2:]}
    numbers.update(junctions)
    numbers.update(lower=('A8_Lanes',2,2,4),upper=('A93_Lanes',2,2,4),viaduct=('Elevated_Mode',0,0,1),cutheight=('Fallback_Surface_Y',0,-2,64))
def ports(prefix):
    lines=[]
    for k,(label,v,a,b) in numbers.items():
        folder=label.split('_A')[0] if k in junctions else 'Lanes per direction'
        if k in ['canopy','bankdepth','cutmin','mergegap','deepdepth','tunneldepth','earthworks','clearance','cutheight','trench','bench']:folder='Earthworks'
        if k in ['railturn','piermin','viaduct','pierdepth','pierspan']:folder='Viaduct'
        lines.append(f'{prefix}{k} = number_input name="{label}" integer=true value={v} paramUi.min={a} paramUi.max={b} paramUi.step=1 paramUi.folder="{folder}"')
        if k=='viaduct':lines[-1]+=' paramUi.widget=TOGGLE'
    if prefix=='top_':
        lines.append('top_cutaway = number_input name="Cutaway_Mode" integer=true value=2 paramUi.min=0 paramUi.max=3 paramUi.step=1 paramUi.folder="Earthworks" paramUi.widget=CHOICE paramUi.choices=["ON","CUTAWAY_ONLY","WIREFRAME","OFF"]')
    lines.append(prefix+'draft = number_input name="Layout_Only" integer=true value=0 paramUi.min=0 paramUi.max=1 paramUi.widget=TOGGLE paramUi.folder="Preview"')
    for c in curves:
        help='Draw XZ centerline from end to end. Only approaches beyond the forks move.' if c in curves[:2] else 'Draw the interior bend in XZ. The endpoints and grade are automatic.'
        folder=label.split('_A')[0] if k in junctions else 'Lanes per direction'
        if k in ['canopy','bankdepth','cutmin','mergegap','deepdepth','tunneldepth','earthworks','clearance','cutheight','trench','bench']:folder='Earthworks'
        lines.append(f'{prefix}{c} = curve_input name="{c}" paramUi.folder="Alignments" paramUi.tooltip="{help}"')
    return lines
L=ports('top_')+['hda = assembly name="CloverFlex"','enter hda fresh']+ports('in_')
def node(name,code,args):
    L.extend([name+' = python name="'+name+'"','code '+name+' <<<'])
    if name in ["bank","earthwork_regions"]:
        code=read("paint_map")+"\n"+code
    if name in ["bank","earthwork_regions","road_A94","road_A99","road_A8","road_A93"]:
        code=read("structure")+"\n"+code
    used={k:v for k,v in numbers.items() if k in ['upper','lower'] or k in code}
    for k,(label,v,a,b) in used.items():
        L.append(f'# @param {k} int "{label}" {v} {a} {b}')
    if name=='earthwork_regions': L.append('# @param draft int "Layout_Only" 0 0 1')
    L.extend([read('common'),read('channels') if name in ['bank','earthwork_regions','road_A94','road_A99','road_A8','road_A93'] else '',code,'>>>','set '+name+' '+' '.join(k+'=in_'+k for k in used)+' '+args])
prev=None
for c in curves[::-1]:
    if inn:
        s=read('inn_axis' if c in curves[:2] else 'inn_ramp').replace('VERTICAL',str(c=='A93')).replace('GUIDE',repr(guides[c])).replace('RAISED',str(c in ['Loop','West'])).replace('SIDE','-1' if c in ['Loop','West'] else '1').replace('FORK',c.lower()+'fork')
    elif c in curves[:2]:s=read('axis').replace('VERTICAL',str(c=='A99'))
    else:s=read('ramp').replace('SIGNX','-1' if c[-1]=='W' else '1').replace('SIGNZ','-1' if c[-2]=='N' else '1').replace('ISLOOP',str(c.startswith('Loop')))
    if c in curves[:2]:
        for q in ['NW','NE','SW','SE']:
            s=s.replace('OFFSET'+q,'direct'+q.lower()+c.lower())
    else:
        s=s.replace('RAMPKEY',c.lower().replace('_',''))
    node('road_'+c,s.replace('SOCKET',c),'curve1=in_'+c)
    if prev:L.append('join_'+c+' = merge upper=road_'+c+' lower='+prev)
    prev=('join_' if prev else 'road_')+c
layout=prev
for n in ['finish','bank','barriers','lights']:
    if (D/(n+'.py')).exists():
        code=read(n)
        if n=='bank':
            code='w=29+dx\nhas_paint=routes.has_paint\nif viaduct or cf_mixed:\n    '+(read('elevated')+'\n'+read('paint_bank')).replace('\n','\n    ')+'\nif not viaduct:\n    '+code.replace('\n','\n    ')
        if inn and n=='bank':code=code.replace('w=29+dx','w=14')
        if n=='barriers':
            joins=read('tunnels').split('# the parallel-neighbor guard on the opposite side of the turn.')[1]
            import textwrap
            code+='\n'+read('trim')+'\n'+textwrap.indent(textwrap.dedent(joins),'    ')
        node(n,code,'geometry='+prev+(' geometry2='+layout if n=='bank' else ''))
        prev=n
L.extend(['preview = switch name="View"','set preview index=in_draft in0='+prev+' in1='+layout])
def inject(template,token,script,indent):
    return template.replace('# '+token,read(script).replace('\n','\n'+' '*indent))
tunnels=inject(inject(read('tunnels'),'PORTAL_FIELD','portal_field',12),'PORTAL_FACE','portal_face',16)
node('earthwork_regions',inject(read('heavy'),'PORTAL_WINGS','portal_wings',4).replace('# TUNNELS',tunnels.replace('\n','\n    ')).replace('# TRENCH',read('trench')),'geometry=preview draft=in_draft geometry2='+layout)
node('groups',read('groups'),'geometry=earthwork_regions')
prev='groups'
L.extend(['output '+prev,'arrange','leave'])
for k,(label,v,a,b) in numbers.items():L.append(f'connect top_{k} -> hda.{label}')
L.append('connect top_draft -> hda.Layout_Only')
for c in curves:L.append(f'connect top_{c} -> hda.{c}')
L.extend(['output hda','display hda','arrange'])
p=D.parent/'highway/CloverFlex.vgs'
if inn:
    p=D.parent/'highway/InntalFlex.vgs'
    L=[line.replace('name="CloverFlex"','name="InntalFlex"') for line in L]
p.write_text('\n'.join(L)+'\n')
print(run('run',p,'--out',p.with_suffix('.lasm'),'--eval'))


