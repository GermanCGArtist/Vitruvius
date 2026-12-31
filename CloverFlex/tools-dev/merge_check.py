from dump import *
params=json.loads((root/'stage/fork.json').read_bytes())
data=params['__vitruvius_route_paint']
rid='A94.EB'
template=data['spans'][rid][0]
def stroke(i,a,b,v):
 return dict(template,id=str(i),startOffset=a,endOffset=b,value=v)
data['spans']={rid:[stroke(1,5,45,7),stroke(2,61,110,7),stroke(3,121,174,6),stroke(4,111,120,4)]}
for gap in [16,0]:
 params['Tunnel_Merge_Distance']=gap
 p=root/'stage/gap.json'
 p.write_text(json.dumps(params))
 out=root/'stage/gap.txt'
 subprocess.run([java,'-Xmx5G','-cp',str(root/'stage')+';'+cp,'Dump',str(root/'release/earthworks.lasm'),str(out),str(p),'scene'],check=True,stdout=subprocess.DEVNULL)
 roof={int(x)+274 for x,y,z,m in map(str.split,out.open()) if int(z)==10 and 5<=int(y)<=10}
 print(gap,sorted(roof & set(range(46,61))),flush=True)
 assert all((i in roof)==bool(gap) for i in range(46,61))
 assert not any(i in roof for i in range(111,121))
