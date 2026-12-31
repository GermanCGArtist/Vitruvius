def export(name,parts):
    lines=['pave = block_state_input name="Pavement" block=minecraft:'+palette['road'],'paint = block_state_input name="Markings" block=minecraft:'+palette['stripe']]
    prev=''
    if len(parts)>1:parts=['Kreuz']
    for part in parts:
        rows=collections.defaultdict(list)
        for (x,y,z),(group,m) in cells.items():
            if group==part or part=='Kreuz':rows[m,y,z].append(x)
        spans=collections.defaultdict(list)
        for (m,y,z),xs in rows.items():
            x0=x1=min(xs)
            for x in sorted(xs)[1:]:
                if x!=x1+1:
                    spans[m,x0,y,x1].append(z)
                    x0=x
                x1=x
            spans[m,x0,y,x1].append(z)
        boxes=collections.defaultdict(list)
        for (m,x0,y,x1),zs in spans.items():
            a=b=min(zs)
            for z in sorted(zs)[1:]:
                if z!=b+1:
                    boxes[m].append((x0,y,a,x1,b))
                    a=z
                b=z
            boxes[m].append((x0,y,a,x1,b))
        lines+= [part+' = python name="'+part+'"','code '+part+' <<<','# @param asphalt block "Pavement" "minecraft:basalt[axis=y]"','# @param white block "Markings" "minecraft:white_concrete_powder"']
        for m,rs in boxes.items():
            mat={'road':'asphalt','stripe':'white'}.get(m,'"minecraft:'+palette[m]+'"')
            for i in range(0,len(rs),200):
                lines+=['for x,y,z,u,v in '+str(rs[i:i+200])+':','    geo.fill(x,y,z,u,y,v,'+mat+')']
        lines+=['>>>','set '+part+' asphalt=pave white=paint']
        if prev:
            lines+=['join'+part+' = merge upper='+part+' lower='+prev]
            prev='join'+part
        else:prev=part
    lines+=['output '+prev,'display '+prev,'arrange']
    (H/(name+'.vgs')).write_text('\n'.join(lines)+'\n',encoding='utf8')
