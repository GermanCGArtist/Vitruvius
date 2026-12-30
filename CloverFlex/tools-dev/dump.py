from verify import *
cp=Path('tmp/cli.args').read_text().split('"')[1]
def dump(name,src):
    subprocess.run([java,'-Xmx3G','-cp',str(root/'stage')+';'+cp,'Dump',str(src),str(root/'stage'/(name+'.txt'))],check=True)
if __name__=='__main__':dump('default',root/'highway/CloverFlex.lasm')
