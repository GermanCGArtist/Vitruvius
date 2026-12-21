"""Generate site navigation, offline help and example manifests from handbook sources."""
import hashlib, json, re
from pathlib import Path
root = Path('handbook')
def title(p):
    return next(s[2:].strip() for s in p.read_text().splitlines() if s.startswith('# '))
def slug(p):
    return p.relative_to(root).with_suffix('').as_posix().removesuffix('/README')
def digest(p):
    return hashlib.sha256(p.read_bytes()).hexdigest()
groups = [('Field guides','field'),('Workbench projects','course'),('Node encyclopedia','nodes'),('Reference','reference')]
cfg=Path('mkdocs.yml')
nav=cfg.read_text().split('nav:\n')[0]+'nav:\n'
def item(p,depth=1):
    return '  '*depth+'- '+json.dumps(title(p),ensure_ascii=False)+': '+p.relative_to(root).as_posix()+'\n'
nav+=item(root/'index.md')+item(root/'start.md')+item(root/'academy.md')
for label,folder in groups:
    pages=sorted((root/folder).glob('*.md'))
    if folder=='course':
        pages=[root/folder/(level+'.md') for level in ('beginner','intermediate','advanced','expert')]
    if pages:
        nav+='  - '+label+':\n'+''.join(item(p,2) for p in pages)
nav+=item(root/'examples/README.md')
cfg.write_text(nav)
rows=[]
records=[]
for p in sorted(root.rglob('*.md')):
    if p.name=='index.md': continue
    body=re.sub(r'```.*?```','',p.read_text(),flags=re.S)
    body=re.sub(r'\[([^\]]+)\]\([^)]+\)',r'\1',body)
    body=r'\n'.join(' '.join(line.split()) for line in re.sub(r'[*#`]','',body).splitlines()[1:] if not line.startswith('|---')).strip()
    rows.append('\t'.join((title(p),slug(p),body)))
    records.append(dict(topic=slug(p),source=str(p),sha256=digest(p),runtime='pending'))
resource=Path('src/main/resources/assets/vitruvius/handbook.tsv')
resource.parent.mkdir(parents=True,exist_ok=True)
resource.write_text('\n'.join(rows)+'\n')
def save(p,items):
    p.write_text(json.dumps(items,indent=2,ensure_ascii=False)+'\n')
save(root/'coverage.json',records)
save(root/'examples/catalog.json',[dict(id=p.stem,file=p.name,sha256=digest(p),target='2.0.0-alpha.109',runtime='pending') for p in sorted((root/'examples').glob('*.vgs'))])
import base64
resource.with_name('examples.tsv').write_text(''.join(
    p.stem+'\t'+base64.b64encode(p.read_bytes()).decode('ascii')+'\n'
    for p in sorted((root/'examples').glob('*.vgs'))))
