from inntal import *
for side,start,step in tapers:
 print(start)
 for r in range(25,10,-1):
  print(r,''.join({'road':'.','stripe':'#','earth':' ','post':'P'}.get(cells.get((start+k*step,0,r*side),('','earth'))[1],'|') for k in range(-49,15)))
print('ends',[(x,z,y) for (x,z),(y,p) in rails.items() if sum((x+u,z+v) in rails and abs(rails[x+u,z+v][0]-y)<=1 for u,v in steps)<2][:50])
