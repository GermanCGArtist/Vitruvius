from cases import *
from controls import presets
for name,lanes in [('four',[4,2]),('edit',[4,4]),('small',[2,2])]:
 pts=presets()
 if name=='edit':
    pts['Loop_NW'][3]=[-114,2,-56]
    pts['Direct_NE'][7]=[126,0,-117]
    pts['Loop_SE'][0]=[76,0,18]
 case(name,lanes,pts)
 subprocess.run([sys.executable,str(root/'tools-dev/light_check.py'),name],check=True)
