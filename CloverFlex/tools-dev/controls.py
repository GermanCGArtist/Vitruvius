from pathlib import Path
import math,json
D=Path(__file__).resolve().parents[1]
def presets():
    points={'A94':[[x,0,0] for x in [-274,-240,-196,0,196,240,274]],'A99':[[0,0,z] for z in [-278,-244,-200,0,200,244,278]]}
    for q in ['NW','NE','SW','SE']:
        sx=-1 if 'W' in q else 1
        sz=-1 if 'N' in q else 1
        arc=[]
        for i in range(1,16):
            t=i*1.5*math.pi/16
            arc.append([sx*round(62+40*math.sin(t)),round(10*min(1,max(0,(i-2)/12))),sz*round(66-40*math.cos(t))])
        points['Loop_'+q]=arc
        pts=[]
        for i in range(1,9):
            t=i/8
            k=1-t
            pts.append((round(28*k**3+84*k*k*t+219*k*t*t+106*t**3),round(194*k**3+471*k*k*t+423*k*t*t+106*t**3)))
        points['Direct_'+q]=[[sx*x,0,sz*(z+4)] for x,z in pts+[(v,u) for u,v in reversed(pts[:-1])]]
    return points
if __name__=='__main__':
    from cases import case
    case('seeded',[3,2],presets())
