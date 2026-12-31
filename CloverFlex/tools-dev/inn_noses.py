# Find the actual end of the island after the ramp and A8 masks meet.
# Remove the automatic perimeter stripe on the outside of emergency shoulders.
for X,H,Z in geo1.group("UnmarkedShoulder"):
    if geo.get(X,H,Z)==paint:
        geo.set(X,H,Z,road)
for sign,start,step in [(-1,-172+westfork,-1),(-1,-55+loopfork,1),(1,-143+southfork,-1),(1,143+eastfork,1)]:
    inner=15+dz
    for offset in range(-44,1):
        nose=start+step*offset
        if not geo.has(nose,0,sign*(inner+1)):
            continue
        if geo.get(nose,0,sign*(inner+1))!="minecraft:gold_block":
            continue
        if geo.get(nose+step,0,sign*(inner+1)) not in [road,paint]:
            continue
        outer=inner
        for j in range(inner+1,inner+6):
            if geo.get(nose,0,sign*j)!="minecraft:gold_block":
                break
            outer=j
        if outer==inner or geo.get(nose,0,sign*(outer+1))!=paint:
            continue
        # Paint the complete junction from the actual connected pavement width.
        # The divider follows the midpoint of the two ramp lanes through the bend.
        line=12+dz
        taper=34
        for t in range(1,taper+1):
            X=nose+t*step
            end=line
            for j in range(line,34+dz):
                if geo.get(X,0,sign*j) not in [road,paint]:
                    break
                end=j
            if end<line+3:
                break
            # Start at the ramp edges and ease both lines onto the A8 grid.
            if t==1:
                initial=end
                entry=outer+1
            fan=(taper-t)/(taper-1)
            target=line+8
            stripe=min(end,round(target+(initial-target)*fan))
            tip=max(line,min(stripe-8,round(line+(entry-line)*fan)))
            divider=round((tip+stripe)/2)
            for j in range(line,end+1):
                m=road
                if j==line and (tip>line or X%8<4):
                    m=paint
                if j==stripe or (j==tip and tip>line):
                    m=paint
                if stripe-tip>=6 and j==divider and X%8<4:
                    m=paint
                if t<=5 and j==inner+1 and tip>j:
                    m="minecraft:gold_block"
                geo.set(X,0,sign*j,m)
        break

# Narrow the paired A93 islands to one post line before the merge.
for sign in [-1,1]:
    for z in range(130,144):
        x=sign*13
        if geo.get(x,0,z)=="minecraft:gold_block" and geo.get(x,0,z+1)==paint:
            for t in range(1,5):
                if geo.get(x,0,z+t) not in [paint,road]:
                    break
                geo.set(x,0,z+t,"minecraft:gold_block")
                for j in [12,14]:
                    if geo.get(sign*j,0,z+t) in [paint,road]:
                        geo.set(sign*j,0,z+t,paint)
            break
