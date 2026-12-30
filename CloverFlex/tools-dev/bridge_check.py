from dump import *
def verify_bridge(name,dx):
 b={}
 p=root/'stage'/(name+'.txt')
 for l in p.read_text().splitlines():
    x,y,z,m=l.split()
    b[int(x),int(y),int(z)]=m.split('[')[0].split(':')[-1]
 dig={}
 for l in Path(str(p)+'.regions').read_text().splitlines():
    if '"DIG"' not in l:continue
    x,y,z,X,Y,Z=map(int,re.findall(r'[xyz]=(-?\d+)',l))
    for u in range(x,X):
        for v in range(z,Z):
            assert (u,v) not in dig
            dig[u,v]=y
 for sign in [-1,1]:
    for x in range(-29-dx,30+dx):
        for a in range(34,39):
            assert dig[x,sign*a]<=1,(x,a)
        for a in range(39,46):
            assert b.get((x,a-39,sign*a))=='dirt',(x,a)
            assert dig[x,sign*a]==a-39,(x,a,dig.get((x,sign*a)))
    for z in range(52,57):
        for a in range(30+dx,40+dx):
            assert b.get((a,39+dx-a,z))=='dirt',(a,z)
            assert (a,z) not in dig or dig[a,z]>39+dx-a,(a,z)
 print(name,'passed')
if __name__=='__main__':
 for name,dx in [('default',0),('seeded',0),('scene33',4)]: verify_bridge(name,dx)

