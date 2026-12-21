"""Rebuild curated cards from the checked-in node reference. Run from repository root."""
from pathlib import Path
import re
source=Path('docs/reference/nodes.md').read_text()
cards={
'shape':('Shape generator','Make a solid test block','Box → Output','Set Size to (5,5,5) and use stone for outline and fill. A solid result contains 125 blocks. With a one-block shell and no fill the 27 interior cells disappear.','If the centre looks empty, check the fill and slice through the middle.','array'),
'value':('Value / Integer','Control several counts','Integer → Array count','Set Integer to 3. Wire it to two Array count inputs. Increase it to 4 and compare both outputs. A four-by-four grid has 16 positions before overlaps.','A wired count follows its upstream value. Change the Integer instead of the local field.','array'),
'array':('Array','Repeat a column','Shape generator → Array → Output','Set Step to (3,0,0) and Count to 5. The first copy starts at zero. The last starts at (5 − 1) × 3 = 12. Increasing Count grows the work in proportion to the number of copies.','If only one copy appears, inspect Step. A zero vector places every copy in the same cells.','value'),
'merge':('Merge','Give one material priority','Stone box + gold block → Merge → Output','Connect a stone box to lower and a gold block to upper. Make sure both occupy the origin. Swap the inputs and inspect that cell. The upper block wins.','If the overlay disappears, disconnect the mask and check that the inputs overlap.','output'),
'output':('Output','Publish the intended result','Merge → Assembly Output','Preview a single shelf row, then connect the complete array to the root geometry input. Compare the row preview with Preview output before saving.','If only one row is published, trace the final wire. An intermediate display flag can show a different stage.','merge')}
for slug,(title,goal,graph,example,tip,related) in cards.items():
    raw=source.split('### '+title+'\n',1)[1].split('\n##',1)[0].strip().removesuffix('---').strip()
    if slug=='shape': raw=raw.split('**Parameters:**')[0].strip()
    assert '**Op:**' in raw
    Path('handbook/nodes/'+slug+'.md').write_text(f"""# {title}

## {goal}

**{graph}**

{example}

**Troubleshooting.** {tip}

## Ports and defaults

{raw}

[Related node]({related}.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
""")
