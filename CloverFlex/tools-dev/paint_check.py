from dump import *
import json,sys
spans={}
def add(r,a,b,v,c="structure_mode"):
 s=spans.setdefault(r,[])
 s.append(dict(id=str(len(s))+r,routeId=r,channelId=c,startAnchor="start",startOffset=a,endAnchor="start",endOffset=b,value=v,confidence=1,falloff="HARD"))
for i in range(1,8):add("A94.EB",10+(i-1)*65,65+(i-1)*65,i)
add("Loop_NW",35,104,7)
add("Direct_SE",40,165,3)
add("A94.EB",80,115,5,"embankment_depth")
add("A94.EB",80,115,2,"embankment_slope")
add("A94.EB",410,430,1,"portal_mask")
add("A94.WB",15,100,2,"grade_offset")
p=root/"stage/testpaint.json"
p.write_text(json.dumps(dict(revision=1,spans=spans)))
subprocess.run([java,"-Xmx5G","-cp",str(root/"stage")+";"+cp,"Dump",sys.argv[1] if len(sys.argv)>1 else str(root/"highway/CloverFlex.lasm"),str(root/"stage/painted.txt"),str(p)],check=True)

b={(int(x),int(y),int(z)):m.strip()[10:].split("[")[0] for x,y,z,m in map(str.split,(root/"stage/painted.txt").open())}
bad=[(x,y,z,b[x,y+i,z]) for (x,y,z),m in b.items() if m in ("basalt","white_concrete_powder") for i in range(1,5) if b.get((x,y+i,z),"torch")!="torch"]
print("obstructions",len(bad),bad[:6],bad[-3:])
assert not bad
if len(sys.argv)==1:
 assert b[-240,2,-10]=="basalt" and b[-240,0,10]=="basalt"
 assert b[80,7,10]=="smooth_stone" and b[170,7,10]=="smooth_stone_slab"
 assert (145,7,10) not in b
 assert any(x==-191 and y<-8 and m=="dirt" for (x,y,z),m in b.items())
 assert any(x==-120 and y==-8 and z>0 for x,y,z in b)
