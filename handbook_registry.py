"""Index the live Workbench enum. Fail when a new operation needs a teaching card."""
from pathlib import Path
import re
root=Path('handbook/nodes')
source=Path('src/main/java/dev/vitruvius/editor/workbench/AssemblyGraph.java').read_text()
ops=re.findall(r'([A-Z_]+)\(Type\.([A-Z_]+)([^)]*)\)',source.split('enum Op {',1)[1].split('public final Type type;',1)[0])
aliases=dict(NUMBER='value', VECTOR='combine-xyz', ALIGN_TOP='align-to-side', CURVE_POINTS='curve-to-points', CURVE_BLOCKS='curve-to-blocks', CURVE_INSTANCE='instance-on-curve', RANDOM='random-value', PYTHON='../reference/python')
aliases.update(dict.fromkeys('ADD SUBTRACT MULTIPLY DIVIDE'.split(),'arithmetic'))
recipes={
'MASK':('Find planting sites','Feed a grass-topped Box into Mask. Match grass blocks, select upward faces and require one free cell. Pass the surface to Scatter and instance flowers.','If the surface is empty, check both the block match and the space above it.'),
'NULL':('Name a reusable stage','Insert Null after the wall before adding an opening. Name it WallBase. Use it as the reference for a second wall variant.','Preview the input and Null together. Their geometry should agree.'),
'MIRROR':('Make a pair of posts','Move a one-block post to X = 3. Reflect it across the X = 0 plane and keep the original. Check for posts on both sides.','If you see one post, move the source away from the plane.'),
'GROUP':('Mark the stones to weather','Name a selection on a stone and wood wall. Match only stone and pass the result to Blast to inspect the group.','Preview the selection downstream. Naming blocks alone does not change their material.'),
'BLAST':('Keep only a window frame','Use Group to name the wood blocks of a facade. Choose that group in Blast and keep its members. Check that the stone disappears.','If wood disappears instead, reverse the keep/delete choice.'),
'REPLACE':('Scatter mossy stone','Replace part of a stone brick wall with mossy stone bricks. Compare a 20 percent share with 100 percent using the same seed.','Use the same seed and source positions when comparing coverage.'),
'SHELL':('Hollow a solid','Feed a solid 5 × 5 × 5 box into Shell. Hollow it with thickness 1 and inspect the centre slice. A closed shell leaves a 3 × 3 × 3 cavity.','Check for holes before trying the fill operation.'),
'OBJECT_MERGE':('Reuse a branch by path','Reference a named Null on an earlier branch. Transform the imported geometry five blocks along X and merge it with the original.','Check the path after renaming a node. Keep the referenced branch independent of its consumer.'),
'DOT':('Route a long wire','Insert Dot between a generator and an Array. Move it away from intersecting connections. Compare the result before and after.','Trace the same input through both sides. Dot leaves the value unchanged.'),
'NOISE':('Create patches of colour','Wire Noise to Paint by field on a broad wall. Compare scale 4 with scale 16, keeping seed and palette fixed.','A field needs a consumer. Preview painted geometry or sample a position.'),
'FIELD_MATH':('Blend two patterns','Connect two Noise fields with different scales. Try multiplying the fields, then sample the result at a fixed point.','If the result is uniformly zero, check for a constant zero on the second input.'),
'FIELD_REMAP':('Sharpen a transition','Map the middle interval of a Noise field from 0.3 to 0.7 onto the full range. Compare the painted wall with the unmodified field.','Separate the low and high values before testing narrow bands.'),
'SAMPLE_FIELD':('Read a value at a point','Connect Noise and set the position to the origin. Change X to 10 and compare. Return to the origin with the same seed to reproduce the first reading.','The result is a number. Use it in a numeric input before sending geometry to Output.'),
'FILTER_POINTS':('Thin a scatter','Connect Scatter and Noise. Compare threshold 0.2 with 0.8 in threshold mode. Use identical input points and instance a visible block on the survivors.','A higher threshold should never add points in threshold mode. Check whether probability mode is active.'),
'PAINT_BY_FIELD':('Weather a facade','Connect the wall to Geometry and Noise to Field. Set two contrasting palette entries. Change the seed and compare material patches along the same silhouette.','Check the palette ranges if every block gets the same material.'),
'FIELD_INPUT':('Expose a material pattern','Pass a parent Noise field into a group through Field input. Connect it to Paint by field inside the group. Change the parent seed.','Check the exposed type. A field supplies a value at each position, unlike one fixed number.')}
lines=['# Workbench operation index','','Generated from the development branch’s AssemblyGraph.Op declaration. The input column lists declared socket keys. Some nodes add sockets dynamically. The output column shows the base type before user configuration.','','| Operation | Help | Base type | Declared sockets |','|---|---|---|---|']
for name,kind,raw in ops:
    slug=aliases.get(name,name.lower().replace('_','-'))
    if name.endswith('_INPUT') and name!='FIELD_INPUT': slug='subnet-input-nodes'
    sockets=', '.join(re.findall('"([^"]+)"',raw)) or '—'
    path=root/(slug+'.md')
    if name in recipes:
        task,how,tip=recipes[name]
        title=name.capitalize().replace('_',' ')
        path.write_text(f'# {title}\n\n## {task}\n\n{how}\n\n**Check your graph.** {tip}\n\n## Declared ports\n\n- Operation `{name}`\n- Base output `{kind}`\n- Socket keys {sockets}\n\n[All operations](../reference/operations.md) · [Cookbook](../field/cookbook.md)\n')
    assert path.exists(), name
    title=path.read_text().splitlines()[0][2:]
    lines.append(f'| `{name}` | [{title}](../nodes/{slug}.md) | {kind} | {sockets} |')
assert len(ops)>=60
Path('handbook/reference/operations.md').write_text('\n'.join(lines).replace('../nodes/../reference/python.md','python.md')+'\n')
print(len(ops),'registered operations')
