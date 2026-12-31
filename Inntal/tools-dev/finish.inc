# Match walls only at the same elevation, including both ends of the span.
walls={k for k,(p,m) in cells.items() if m.startswith('rail')}
for x,y,z in sorted(walls):
    sides=[d for u,v,d in directions if (x+u,y,z+v) in walls or cells.get((x+u,y,z+v),('',''))[1]=='post']
    if not sides:continue
    key='rail_'+'_'.join(sides)
    up=set(sides) not in ({'east','west'},{'north','south'})
    palette[key]='stone_brick_wall['+','.join([k+'=low' for k in sides]+['up='+str(up).lower()])+']'
    put(cells[x,y,z][0],x,y,z,key)

# Retain the exposed dirt shell, with brick directly below each step.
soil={k for k,v in cells.items() if v==('Banks','earth')}
shell={(x,y,z) for x,y,z in soil if y>=0 and ((x,y+1,z) not in cells or any((x+u,y,z+v) not in cells for u,v in steps))}
lining={(x,y-1,z) for x,y,z in shell}
for x,y,z in soil-shell:
    if (x,y,z) in lining or cells.get((x,y+1,z),('',''))[1] in ('post','basefoot','deck','earth') and (x,y+1,z) not in soil:
        put('Banks',x,y,z,'base')
    else:del cells[x,y,z]
for k in lining:
    if k not in cells:put('Banks',*k,'base')
print('Shell',len(shell),'of',len(soil),'bank cells, brick backing',len(lining))
# Conservative block light. Treat even transparent structures as opaque.
from lighting import illuminate
illuminate(cells,soil,steps)
