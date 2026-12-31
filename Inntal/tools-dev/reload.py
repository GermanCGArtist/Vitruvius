from verify import run,root
import json
from pathlib import Path
paths=[Path(p) for p in json.loads((root/'installed.json').read_text()) if p.endswith('asset.lasm')]
assert len(paths)==16
for p in paths:
    a=json.loads(p.read_bytes())
    assert a['asset']['id']==p.parent.name
    assert set(a['asset']['controls'])<={n['id'] for n in a['graph']['nodes']}
    print(a['name'],run('eval',p),flush=True)
