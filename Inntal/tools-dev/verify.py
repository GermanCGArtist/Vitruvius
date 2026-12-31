from pathlib import Path
import subprocess,os,re,sys,json
root=Path(__file__).resolve().parents[1]
java=next((Path(os.environ['APPDATA'])/'ModrinthApp/meta/java_versions').glob('zulu25*/bin/java.exe'))
def run(*args):
    p=subprocess.run([java,'-Xmx3G','@tmp/cli.args',*args],capture_output=True,encoding='utf8',errors='replace')
    msg=p.stdout+p.stderr
    if p.returncode or 'blocks=' not in msg:
        raise RuntimeError(msg[-550:])
    return re.search(r'blocks=.+',msg)[0]
if __name__=='__main__':
    for p in sorted((root/'highway').glob('*.vgs')):
        if len(sys.argv)>1 and sys.argv[1] not in p.name: continue
        try:
            print(p.stem,run('run',p,'--out',p.with_suffix('.lasm'),'--eval'),flush=True)
            if p.name.startswith('highway_'):
                t=p.read_text(encoding='utf8').splitlines()
                t[1]='top_route = curve curvePoints=[[0,0,0],[32,2,8],[55,4,24],[68,6,56]]'
                test=root/'stage'/(p.stem+'_test.vgs')
                test.write_text('\n'.join(t),encoding='utf8')
                print('bend',run('run',test,'--eval'),flush=True)
                print('original',run('eval',Path('highway')/p.with_suffix('.lasm').name),flush=True)
        except Exception as e: print('FAILED',p.stem,str(e),flush=True)
