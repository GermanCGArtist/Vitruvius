import math

# Sample the actual spline path in horizontal block units. Each pixel belongs
# to the nearest station and its signed normal offset, even on outside bends.
def sweep(path, radius):
    samples = []
    carry = 0.0
    for i in range(1,len(path)):
        ax,ay,az = path[i-1]
        bx,by,bz = path[i]
        length = math.sqrt((bx-ax)**2 + (bz-az)**2)
        if length > 0.00001:
            while carry < length:
                t = carry / length
                samples.append((ax+(bx-ax)*t,ay+(by-ay)*t,az+(bz-az)*t))
                carry += 1.0
            carry -= length
    if carry < 0.5 or len(samples)<2:
        samples.append(path[-1])
    owned = {}
    frames = []
    for i in range(len(samples)):
        x,y,z = samples[i]
        a = samples[max(0,i-1)]
        b = samples[min(len(samples)-1,i+1)]
        vx = b[0]-a[0]
        vz = b[2]-a[2]
        length = max(0.00001,math.sqrt(vx*vx+vz*vz))
        dx = vx/length
        dz = vz/length
        frames.append((x,y,z,dx,dz))
        for k in range(-radius*2,radius*2+1):
            d = k*0.5
            u = int(math.floor(x-dz*d+0.5))
            v = int(math.floor(z+dx*d+0.5))
            for shift in range(-1,2):
                px = u + (shift if abs(dx)>=abs(dz) else 0)
                pz = v + (shift if abs(dx)<abs(dz) else 0)
                along = (px-x)*dx+(pz-z)*dz
                if abs(along) <= (0.5 if i==0 or i==len(samples)-1 else 1.15):
                    off = int(math.floor((pz-z)*dx-(px-x)*dz+0.5))
                    key = (px,pz)
                    dist = (px-x)**2+(pz-z)**2
                    if abs(off)<=radius and (key not in owned or dist<owned[key][0]):
                        owned[key]=(dist,i,off)
    return frames,owned
