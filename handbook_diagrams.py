"""Render the handbook's simple labelled flowcharts locally, without a CDN."""
import html, re, subprocess

def render(match):
    body = match[1]
    labels = dict(re.findall(r'(\w+)\["([^"]+)"\]',body))
    graph = ['digraph G { bgcolor="#f7f3eb"; pad=.25; node [shape=box style="filled,rounded" fillcolor="#193538" fontcolor=white fontname="sans-serif" margin=".16,.1"]; edge[color="#aa5b32"];']
    for name,label in labels.items():
        graph.append(f'"{name}" [label="{label}"];')
    alt=[]
    for line in re.sub(r'\["[^"]+"\]', '', body).splitlines():
        if '-->' in line:
            a,b=re.fullmatch(r'\s*(\w+)\s*-->\s*(\w+)\s*',line).groups()
            graph.append(f'"{a}" -> "{b}";')
            alt.append(labels[a]+' to '+labels[b])
    svg=subprocess.check_output(['dot','-Tsvg'],input='\n'.join(graph+['}']),text=True)
    svg=svg[svg.index('<svg'):].replace('<svg ', '<svg role="img" aria-label="'+html.escape('; '.join(alt))+'" ',1)
    svg=re.sub(r' id="[^"]+"','',svg)
    return '<div class="diagram">'+svg+'</div>'

def on_page_markdown(markdown, **kwargs):
    return re.sub(r'```mermaid\nflowchart TD\n(.*?)```',render,markdown,flags=re.S)
