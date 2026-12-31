from pathlib import Path
import collections,re,sys
p=Path(__file__).resolve().parents[1]/'stage'/('mixed'+sys.argv[1]+'.txt')
depth=int(sys.argv[1].split('_')[0])
air={}
for l in Path(str(p)+'.regions').read_text().splitlines():
 x,y,z,X,Y,Z=map(int,re.findall(r'[xyz]=(-?\d+)',l))
 for i in range(x,X):
  for j in range(z,Z):
   a=air.get((i,j),0)
   mask=((1<<(Y-y))-1)<<(y+2)
   assert not a&mask,(i,j)
   air[i,j]=a|mask
top={}
for l in p.read_text().splitlines():
 x,y,z,m=l.split()
 k=int(x),int(z)
 if not any(t in m for t in ['torch','iron_bars','brick_wall']):
  top[k]=max(int(y),top.get(k,-2))
def elevation(k):
 y=depth
 a=air.get(k,0)
 while y>=0 and a&(1<<(y+2)):y-=1
 return max(y,top.get(k,-2))
bad=[]
for x,z in air:
 for i,j in [(x+1,z),(x-1,z),(x,z+1),(x,z-1)]:
  delta=elevation((i,j))-elevation((x,z))
  if delta>1 and elevation((i,j))>top.get((i,j),-2):
   bad.append((delta,i,j,x,z))
print(len(bad),collections.Counter(t[0] for t in bad),sorted(bad,reverse=True)[:6])

for z in range(25,60):
 print(z,''.join('W' if top.get((x,z),-1)>=4 and elevation((x,z))==top[x,z] else "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ"[elevation((x,z))] for x in range(77,118)))
for z in range(151,168):
 print(z,''.join('W' if top.get((x,z),-1)>=4 and elevation((x,z))==top[x,z] else "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ"[elevation((x,z))] for x in range(0,49)))
