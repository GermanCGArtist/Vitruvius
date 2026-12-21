from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import urlsplit,unquote
class Links(HTMLParser):
 def handle_starttag(self,tag,attrs):
  a=dict(attrs)
  if 'id' in a:ids[p].add(a['id'])
  if tag in ('a','img'):
   url=urlsplit(a.get('href',a.get('src','')))
   if url.scheme or url.netloc or url.path.startswith('/'):return
   target=(p.parent/unquote(url.path)).resolve() if url.path else p
   if target.is_dir():target=target/'index.html'
   links.append((p,target,url.fragment))
ids={};links=[]
for p in Path('site').resolve().rglob('index.html'):
 ids[p]=set();Links().feed(p.read_text())
bad=[(p.name,t.name,f) for p,t,f in links if not t.exists() or (f and t in ids and unquote(f) not in ids[t])]
print(len(ids),len(links),len(bad),bad[:8])
if bad: raise SystemExit("Broken handbook links")
