from inntal import *
print('fence',len(fences))
print('ends',[(x,z,y,p) for (x,z),(y,p) in fences.items() if sum((x+u,z+v) in fences and abs(fences[x+u,z+v][0]-y)<=1 for u,v in steps)<2][:40])
print('near',[(x,z,y,p) for (x,z),(y,p) in fences.items() if any((x+u,z+v) in fences and abs(fences[x+u,z+v][0]-y)>1 for u,v in steps)][:20])
print('under',[(x,y,z,m) for (x,y,z),(p,m) in cells.items() if abs(x)<=12 and 4<=abs(z)<=15 and 0<y<8][:20])
print('bank',[(x,z,y) for (x,y,z),(p,m) in cells.items() if p=='Banks' and y>0 and clearance.get((x,z),30)<5][:10])
print('fence clash',[(x,z,y,p) for (x,z),(y,p) in fences.items() if (x,z) in footprint and abs(z)>49][:15])
print('walls',[(x,z,y,p) for (x,z),(y,p) in fences.items() if (x,y-1,z) not in cells][:15])
