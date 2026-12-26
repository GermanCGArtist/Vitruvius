# Python reference: curves, guides, handles and validation

These names exist in every [Python node](../user-guide/assembly-workbench.md#python-node). They only record data. A control named like one of them (`# @param guides ...`) takes its place, so older scripts keep working. An unknown argument is an error.

Positions are block coordinates; a whole number is the centre of a block. Axes and directions are `"x"`, `"-y"`, `"north"`, `"up"`, or a vector. Colours are `"#RRGGBB"`.

## `curve1`

The curve wired into **Curve 1**, or `None`.

| Member | Value |
|---|---|
| `points`, `ids` | Control points in order, and their lasting IDs |
| `path` | The points of the drawn path (more than `points` for a smooth curve) |
| `segments` | Segments in order: `index`, `first`, `last`, `start`, `end`, `length`, `distance` (from the start), `direction`, `axis`, `vertical`, `cells`, `label` |
| `cells`, `owners`, `distances` | Every block passed, in order and with repeats; the segment and the distance of each |
| `repeated` | Blocks passed more than once |
| `length`, `closed`, `count()` | |
| `at(distance)`, `trim(start, end)` | A position; a shorter curve that keeps its point numbers |

## `guides`

| Call | Draws |
|---|---|
| `line(points)` | A line. `points` is a list or a curve |
| `arrow(start, end)` | An arrow. Or `arrow(start, direction="x", length=3)`, or `arrow(points=curve1, spacing=4)` for arrows along a path |
| `label(position, label)`, `point(position, label)` | Text, a marker |
| `box(minimum, maximum)`, `ring(center, axis, radius)` | |
| `dimension(start, end, label)` | A measured line |
| `clear()` | Removes this script's guides |

All take `id`, `label`, `color`, `width`, `opacity`, `dashed`, `flow` (moving dashes), `closed`, `xray`, `visible`.

## `handles`

Each needs a unique `id`.

| Call | Edits |
|---|---|
| `axis(id, position, axis, parameter)` | A number. `along=curve1` slides along a curve |
| `position(id, position, parameter)` | A vector; `axes="xz"` limits it |
| `rotation(id, center, axis, parameter, radius=3, snap_degrees=15)` | An angle |
| `scale(id, position, parameter, uniform=...)` | A number or a vector |
| `radius(id, center, axis, radius, parameter)` | A radius |
| `toggle(id, position, parameter, icon="arrow")` | A bool |
| `direction(id, position, parameter, choices)`, `choice(...)` | One of the choices |
| `curve(id, curve=curve1)` | The control points of the Curve node |
| `connection(id, position, direction, connection_type, role="output", required=False, snap_distance=1.5)` | Nothing: a socket. Roles are `input`, `output`, `both` |

`axis` and `position` can move control points in place of a parameter: `curve=curve1, points=[3]`.

`parameter` is the name of a `# @param`, a path such as `"../Tower/height"`, up to three names for x, y and z, or `{"x": "width"}`. `also=[{"parameter": "depth", "scale": 0.5}]` changes more parameters in the same undo step.

**Look:** `label`, `tooltip`, `icon`, `group`, `color`, `hover_color`, `active_color`, `size`, `opacity`, `screen_size`, `xray`, `visible`, `enabled`, `selected_only`, `priority`, `space` (`"local"` or `"world"`).

**Value:** `snap`, `minimum`, `maximum`, `sensitivity`, `scale`, `offset`, `invert`, `quantize`, `round`, `logarithmic`, `remap=((0, 10), (0, 1))`, `expression`.

**Curves:** `spline_type` (`polyline`, `orthogonal`, `bezier`, `catmull_rom`), `routing`, `diagonal`, `snap`, `snap_to`, `editable`, `preserve_elevation`, `allow_extrude`, `allow_move`, `allow_insert`, `allow_delete`, `allow_segment_edit`, `show_indices`, `show_lengths`, `show_directions`, `show_gizmo`.

`clear()`, `group(name, ids)`, `visible(ids, value)`, `enabled(ids, value)` and `transform(offset, turns, ids)` change handles this script has already declared; without `ids`, all of them.

## `validation`

| Call | Does |
|---|---|
| `error(id, title, message)`, `warning(...)`, `info(...)` | Reports a finding. An error blocks placement, unless `block_placement=False` |
| `point(point, id, title, message)`, `segment(...)`, `position(...)`, `bounds(minimum, maximum, ...)` | The same, about one place; `severity="error"` |
| `require(condition, id, title, message)` | Reports when the condition is false, and returns it |
| `curve(curve1, checks, minimum=0, clearance=0)` | Runs the built-in route checks; `True` without errors |
| `is_valid()`, `count()`, `clear()` | |

Findings take `points`, `segments`, `positions`, `suggestion`, `curve` and `fix`. The checks are `duplicates`, `retrace`, `overlap`, `crossing`, `diagonal`, `grid`, `length`, `clearance` and `collinear`. `clearance` is the least distance between the centres of two parallel runs; 2 leaves one block between them.

`fix` names one of the editor's own corrections, for example `fix={"kind": "set_parameter", "parameter": "length", "amount": 40, "label": "Use 40"}`. It is offered as **Suggest fix** and never applied by itself.
