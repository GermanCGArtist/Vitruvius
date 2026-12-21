"""Collect fresh Minecraft screenshots from a dedicated instance after manual staging."""
import argparse, json, shutil, struct, time, hashlib
from pathlib import Path
scenes={
    'asset':'Open Asset Browser and select the cottage asset.',
    'move':'Place the asset and select its X gizmo.',
    'saved':'Reopen the saved project with that asset visible.',
    'before':'Frame the test bank with the excavation OFF.',
    'after':'Without changing the camera, switch the excavation ON.',
    'graph':'Open the shelf example and frame the parent graph.',
    'rows':'Change Rows to five and show the result and count together.',
}
def collect(folder,dest,version,timeout):
    dest.mkdir(parents=True,exist_ok=True)
    for key,prompt in scenes.items():
        path=dest/(key+'.png')
        if path.exists(): continue
        seen=set(folder.glob('*.png'))
        print(key,prompt,'Press the Minecraft screenshot key once.',flush=True)
        end=time.monotonic()+timeout
        while time.monotonic()<end:
            new=set(folder.glob('*.png'))-seen
            if len(new)>1: raise RuntimeError('Multiple new images. Review the folder and resume.')
            if new:
                source=new.pop()
                data=source.read_bytes()
                if data.startswith(b'\x89PNG\r\n\x1a\n') and data.endswith(b'IEND\xaeB`\x82'):
                    w,h=struct.unpack('>II',data[16:24])
                    if (w,h)!=(1920,1080): raise ValueError(f'Expected 1920x1080, got {w}x{h}')
                    path.write_bytes(data)
                    path.with_suffix('.json').write_text(json.dumps(dict(scene=key,build=version,
                        sha256=hashlib.sha256(data).hexdigest(),instruction=prompt,reviewed=False),indent=2))
                    break
            time.sleep(.5)
        else: raise TimeoutError('No complete screenshot. Resume with the same destination.')
if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('screenshots',type=Path)
    p.add_argument('destination',type=Path)
    p.add_argument('--build',required=True)
    p.add_argument('--timeout',type=int,default=300)
    a=p.parse_args()
    if not a.screenshots.is_dir(): p.error('Choose an existing Minecraft screenshots folder')
    collect(a.screenshots,a.destination,a.build,a.timeout)
