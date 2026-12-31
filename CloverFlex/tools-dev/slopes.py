from dump import *
def slopes(name):
 f=root/'stage'/(name+'.txt')
 cut={}
 for line in Path(str(f)+'.regions').read_text().splitlines():
    if '"DIG"' not in line:continue
    a,b,c,A,B,C=map(int,re.findall(r'[xyz]=(-?\d+)',line))
    for x in range(a,A):
        for z in range(c,C):cut[x,z]=b-1
 ground={}
 exclude=set()
 for line in f.read_text().splitlines():
    x,y,z,m=line.split()
    x,y,z=int(x),int(y),int(z)
    if y>=8:continue
    m=m.split('[')[0].split(':')[-1]
    if m in ['dirt','smooth_stone','white_concrete_powder','basalt']:
        ground[x,z]=max(ground.get((x,z),-2),y)
    if m in ['stone_bricks','stone_brick_stairs']:ground[x,z]=max(ground.get((x,z),-2),y)
    if m in ['smooth_stone','stone_brick_stairs','stone_brick_wall']: exclude.add((x,z))
 def h(k):return max(cut.get(k,7),ground.get(k,-2))
 bad=[]
 for x,z in cut:
    if abs(x)>=273 or abs(z)>=277:continue
    for u,v in [(0,1),(1,0),(-1,0),(0,-1)]:
        k=x+u,z+v
        if k not in exclude and (x,z) not in exclude and h(k)-h((x,z))>1:bad.append((x,z,h((x,z)),k,h(k)))
 print(name,len(bad),bad[-4:])
if __name__=='__main__':
 for n in ['default','seeded','scene33']: slopes(n)


