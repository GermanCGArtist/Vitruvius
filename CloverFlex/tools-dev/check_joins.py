from dump import *
subprocess.run([java,'-Xmx2G','-cp',str(root/'stage')+';'+cp,'CheckJoins','scene_tunnel.txt','shifted42.txt'],cwd=root/'stage',check=True)
