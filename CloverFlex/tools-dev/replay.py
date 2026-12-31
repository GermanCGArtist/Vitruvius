from dump import *
params=json.loads((root/'stage/fork.json').read_bytes())
f=root/'stage/overrides.json'
f.write_text(json.dumps(params))
out=root/'stage/replay.txt'
subprocess.run([java,'-Xmx5G','-cp',str(root/'stage')+';'+cp,'Dump',str(root/'release/earthworks.lasm'),str(out),str(f),'scene'],check=True)
b={(int(x),int(y),int(z)):m.strip()[10:].split("[")[0] for x,y,z,m in map(str.split,out.open())}
bad=[(x,y,z,b[x,y+i,z]) for (x,y,z),m in b.items() if m in ("basalt","white_concrete_powder") for i in range(1,5) if b.get((x,y+i,z),"torch")!="torch"]
print("obstructions",len(bad),bad[:6])
print("crossing dirt",sum(m=="dirt" and abs(x)<30 and abs(z)<50 for (x,y,z),m in b.items()))
assert not bad
assert not any(m=="dirt" and abs(x)<30 and abs(z)<50 for (x,y,z),m in b.items())
for X in [182,-183]:
 for x in range(X-6,X+7):
  for z in range(-32,-26):
   if b.get((x,0,z)) in ["basalt","white_concrete_powder"]:
    assert any((x,y,z) in b for y in range(5,11)), (x,z)
print("both fork roofs covered")

for x,start in [(10,-180),(-10,-178)]:
 heights=[]
 for z in range(start+1,start+10):
  heights.append(next((y for y in range(-2,-11,-1) if b.get((x,y,z))=="dirt"),None))
 print("end slope",x,heights)
 assert heights[:8]==[-2,-2,-3,-4,-5,-6,-7,-8]
 assert all(b.get((x,h-1,start+i+1))=="stone_bricks" for i,h in enumerate(heights[:8]))

for z in range(-36,-33):
 assert all(b.get((x,2,z))!="iron_bars" for x in range(-191,-182))
assert any(b.get((x,2,-35))=="smooth_stone" for x in range(-189,-182))
print("fork wall sealed")
for z in [1,26,10]:
 print("profile",z,[max([y for y in range(1,10) if (x,y,z) in b] or [0]) for x in range(-229,-245,-1)])
