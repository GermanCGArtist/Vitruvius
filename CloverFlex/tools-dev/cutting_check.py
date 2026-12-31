from dump import *
params=json.loads((root/'stage/cutting.json').read_bytes())
f=root/'stage/overrides.json'
f.write_text(json.dumps(params))
out=root/'stage/cutting.txt'
subprocess.run([java,'-Xmx5G','-cp',str(root/'stage')+';'+cp,'Dump',str(root/'release/earthworks.lasm'),str(out),str(f),'scene'],check=True)
b={(int(x),int(y),int(z)):m.strip()[10:].split("[")[0] for x,y,z,m in map(str.split,out.open())}
bad=[(x,y,z,b[x,y+i,z]) for (x,y,z),m in b.items() if m in ("basalt","white_concrete_powder") for i in range(1,5) if b.get((x,y+i,z),"torch")!="torch"]
print("obstructions",len(bad),bad[:6])
print("crossing dirt",sum(m=="dirt" and abs(x)<30 and abs(z)<50 for (x,y,z),m in b.items()))
assert not bad
assert not any(m=="dirt" and abs(x)<30 and abs(z)<50 for (x,y,z),m in b.items())
