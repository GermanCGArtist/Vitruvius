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
assert not bad, "exposed native cliff above road or roof"
# Check the actual terrain touching the back of each exposed wing.
contacts=[]
for (x,z),y in top.items():
 if y<5 or y>=depth or elevation((x,z))!=y:continue
 if not any((top.get(q,-2)<=y-3 and elevation(q)<=y-3) for q in [(x+1,z),(x-1,z),(x,z+1),(x,z-1)]):continue
 for k in [(x+1,z),(x-1,z),(x,z+1),(x,z-1)]:
  if elevation(k)>top.get(k,-2) and k in air:
   contacts.append((y-elevation(k),x,z))
print('wall to ground',len(contacts),collections.Counter(i for i,x,z in contacts), sorted(contacts,reverse=True)[:3])
