"""Generate handbook node cards from the checked-in alpha.84 reference."""

from dataclasses import dataclass
from pathlib import Path
import re


@dataclass(frozen=True)
class Card:
    slug: str
    goal: str
    graph: str
    recipe: str
    troubleshooting: str
    related: str


CARDS = {
    "Block": Card(
        "block", "Place an origin marker", "Block → Output",
        "Choose `minecraft:gold_block` and connect the Block to Output. The preview should show one gold block at (0, 0, 0).",
        "If a bed or door places two halves, review Complete beds or Single door half in the node parameters.",
        "block-state",
    ),
    "Shape generator": Card(
        "shape", "Make a solid test block", "Shape generator → Output",
        "Choose Box, set Size to (5, 5, 5), and use stone for outline and fill. A solid result contains 125 blocks. Clearing the fill with a one-block shell removes the 27 interior cells.",
        "If the center looks empty, check the fill and slice through the middle.",
        "array",
    ),
    "Value / Integer": Card(
        "value", "Control two repeat counts together", "Integer → two Array count sockets",
        "Wire an Integer set to 3 to the Count of two Arrays chained along X and Z. Use steps wider than the asset on each axis. Changing the Integer to 4 gives a four-by-four grid of 16 copies.",
        "A wired Count follows its upstream value. Change the Integer to update both Arrays.",
        "array",
    ),
    "Block state": Card(
        "block-state", "Share a material across generators", "Block state → Block and Shape generator",
        "Choose `minecraft:stone_bricks`. Wire the node to a Block's Block state and a Shape generator's Outline block. Change the shared value to inspect the material update in both previews.",
        "If a solid shape still contains its previous material, inspect its separate Fill block socket.",
        "shape",
    ),
    "Edit": Card(
        "edit", "Paint a doorway into a blank wall", "Shape generator → Edit → Output",
        "Feed a stone Box sized (7, 5, 1) into Edit. Select Erase and paint a two-block-high opening from the bottom edge in the 3D preview. Switch to Replace and paint the rim with a contrasting brush block.",
        "If brush strokes have no effect, check that Edit is displaying in the preview and that the tool is set to Erase or Replace.",
        "cut",
    ),
    "Transform": Card(
        "transform", "Rotate and place an entrance stair", "Block → Transform → Output",
        "Choose an oak stair with `facing=east`. Set Y rotation to 90° and offset to (4, 0, 0). Check the stair at X = 4 and compare its facing with the source.",
        "If a rotation reports an invalid block state, inspect the block named in the error. Try a Y-only turn for assets that require an upright orientation.",
        "align-to-side",
    ),
    "Array": Card(
        "array", "Repeat a column", "Shape generator → Array → Output",
        "Feed in a one-block-wide column. Set Step to (3, 0, 0) and Count to 5. The first copy starts at zero and the last starts at (5 − 1) × 3 = 12 blocks along X.",
        "If only one copy appears, inspect Step. A zero vector places every copy in the same cells.",
        "value",
    ),
    "Align to side": Card(
        "align-to-side", "Center a cap on a post", "Cap and post → Align to side → Merge → Output",
        "Connect a (3, 1, 3) Box to Asset and a (1, 5, 1) post to Support. Choose Top (+Y). Merge the aligned cap with the original post to preview the whole column.",
        "If only the cap appears, trace the support wire into Merge. Align to side outputs the moved asset.",
        "merge",
    ),
    "Merge": Card(
        "merge", "Give one material priority", "Stone box and gold block → Merge → Output",
        "Connect a stone box to Lower and a gold block to Upper. Make sure both occupy the origin. Swap the inputs and inspect that cell. The upper block wins.",
        "If the overlay disappears, disconnect the mask and check that the inputs overlap.",
        "output",
    ),
    "Cut": Card(
        "cut", "Carve a reusable opening", "Wall and doorway box → Cut → Output",
        "Use a wall as Geometry and a narrow, two-block-tall Box as Cutter. Position the cutter with Transform so it overlaps the wall and touches its base. Preview the opening, then move the cutter to relocate it.",
        "If the wall stays solid, preview the cutter and wall in the same coordinate system and check that they overlap.",
        "transform",
    ),
    "Clip": Card(
        "clip", "Inspect a dome cross-section", "Shape generator → Clip → Output",
        "Feed in a Dome and choose Axes mode. Turn Y and Z off and set X to Keep −, leaving Relative to bounds center on. Switch X to Keep + to inspect the opposite half.",
        "If the cut lands at an unexpected X coordinate, check whether Center is an offset from the bounds center or an absolute coordinate.",
        "bounds",
    ),
    "Instance": Card(
        "instance", "Place lamps along a path", "Curve line → Curve to points → Instance → Output",
        "Sample a line from (0, 0, 0) to (12, 0, 0) with spacing 4. Wire those Points to Instance and connect a lantern Block as Asset. Preview the regularly spaced lamps.",
        "If the lamps appear shifted from the points, preview the asset and check its position relative to its origin.",
        "curve-to-points",
    ),
    "Bounds": Card(
        "bounds", "Measure a beam's footprint", "Shape generator → Bounds → Separate XYZ",
        "Create a Box with size (7, 2, 3). Select Size on Bounds. Route its Vector through Separate XYZ to use the measured width, 7, as a Number.",
        "If the highest occupied coordinate seems one block below Max, remember that the maximum corner is exclusive.",
        "separate-xyz",
    ),
    "Math": Card(
        "math", "Compute a count with clearance", "Integer → Math → Array count",
        "Choose Multiply add. Feed a row count of 3 into A, set B to 2 for two posts per row, and set C to 1 for an extra end post. The Array receives a count of 7.",
        "If the result stops at 1, check whether Clamp (0..1) is enabled.",
        "arithmetic",
    ),
    "Add / Subtract / Multiply / Divide": Card(
        "arithmetic", "Convert a width into a panel count", "Add → Subtract → Divide → Multiply",
        "Add two spans of 10 and 6 blocks. Subtract 4 for margins and divide by a panel width of 3 to get 4 panels. Multiply by 2 to count the fasteners for two per panel. Wire each result into the next node's A socket.",
        "If Divide reports a socket error, check the wired or local value on B for zero. For Subtract and Divide, confirm the operand order.",
        "math",
    ),
    "Random value": Card(
        "random-value", "Vary post heights reproducibly", "Repeat Index → Random value → Combine XYZ → Shape generator",
        "In a Repeat body, wire Index to Seed. Set Min to 2, Max to 5, and enable Whole numbers. Use the result as Y in Combine XYZ with X and Z set to 1, then wire Size to a Box and place each post at an index-derived X offset.",
        "If every iteration uses the same seed, check that the Index wire reaches Seed. Individual heights can still repeat with different seeds.",
        "repeat",
    ),
    "Vector math": Card(
        "vector-math", "Double the spacing on a diagonal", "Combine XYZ → Vector math → Array step",
        "Build (2, 0, 1), select Scale, and set Factor to 2. Use the result as the Step of an Array with Count 3 and a single-block asset. The last copy lands at (8, 0, 4).",
        "If the spacing follows the original vector, check the operation and Factor. Scale uses Factor for the multiplier.",
        "combine-xyz",
    ),
    "Vector measure": Card(
        "vector-measure", "Measure the length of a ramp guide", "Two endpoint vectors → Vector measure",
        "Select Distance and enter (0, 0, 0) for A and (3, 4, 0) for B. The resulting Number is 5, which can drive a downstream distance or spacing socket.",
        "If B is hidden, check the operation. Length measures A alone.",
        "curve-line",
    ),
    "Separate XYZ": Card(
        "separate-xyz", "Read the width and height independently", "Shape generator → Bounds → Separate XYZ",
        "Measure a (6, 4, 2) Box with Bounds in Size mode. Use Separate XYZ to take X = 6 for a horizontal pitch calculation and Y = 4 for a height calculation.",
        "If the outputs contain corner coordinates, set Bounds to Size.",
        "bounds",
    ),
    "Combine XYZ": Card(
        "combine-xyz", "Drive a horizontal offset with one number", "Integer → Combine XYZ → Transform",
        "Wire an Integer set to 6 into X, leave Y and Z at 0, and connect the vector to Transform's Offset. A block at the origin moves to (6, 0, 0).",
        "If the block moves vertically, check that the Integer goes into X and that Offset receives the vector.",
        "transform",
    ),
    "Component": Card(
        "component", "Read just the depth of a platform", "Shape generator → Bounds → Component",
        "Measure a (7, 2, 5) Box with Bounds in Size mode. Connect the vector to Component and set Axis to 2. The resulting depth is 5 blocks.",
        "If the result is 2, check Axis. Its default selects Y, which reads the platform thickness.",
        "bounds",
    ),
    "Surface": Card(
        "surface", "Find placement cells above a platform", "Shape generator → Surface → Scatter → Instance",
        "Generate a (4, 1, 4) Box. Select axis Y and positive direction. Set Scatter count to 16 and Instance a contrasting block at the sampled positions. One block should appear above each of the 16 platform cells.",
        "If markers appear underneath, check Direction. Negative values select faces in the negative axis direction.",
        "scatter",
    ),
    "Scatter": Card(
        "scatter", "Sample decoration positions on a roof", "Roof → Surface → Scatter → Instance",
        "Feed a (5, 1, 5) roof into a Y-positive Surface. Set Scatter count to 5 and seed to 12, then Instance a light at each point. Reusing the seed and unchanged roof reproduces the placement.",
        "If you get fewer lights than requested, check how many exposed cells Surface supplies. Scatter samples distinct cells up to the available count.",
        "surface",
    ),
    "Curve": Card(
        "curve", "Draw a bent path with control points", "Curve → Curve to blocks → Output",
        "Enter control points (0, 0, 0), (6, 0, 0), and (6, 0, 4). Leave Smooth and Closed off to get two straight runs. Flag Curve to inspect the green guide, then wire it into Curve to blocks.",
        "If the path joins its endpoints, clear Closed. If the corner bends, check Smooth.",
        "curve-to-blocks",
    ),
    "Curve line": Card(
        "curve-line", "Lay out a straight diagonal guide", "Curve line → Curve to blocks → Output",
        "Set Start to (0, 0, 0) and End to (8, 0, 4). Flag the line to inspect its endpoints, then rasterize it with Curve to blocks to see the voxel footprint.",
        "If the guide goes straight east, check whether End still has its default Z value of zero.",
        "curve-to-blocks",
    ),
    "Curve circle": Card(
        "curve-circle", "Preview a semicircular border", "Curve circle → Curve to blocks → Output",
        "Keep axis Y, use radius 8, and set Arc to 180°. Flag the curve to inspect the horizontal semicircle, then rasterize the arc with Curve to blocks.",
        "If the arc stands vertically, check Axis. Axis Y puts the circle in the XZ plane.",
        "curve-to-blocks",
    ),
    "Instance on curve": Card(
        "instance-on-curve", "Orient benches along a walkway", "Curve circle and bench asset → Instance on curve → Output",
        "Build a short bench along local +X and feed it into Asset. Use a horizontal arc for Curve, set Spacing to 4 and Start offset to 2, and preview with Align to curve on.",
        "If the benches turn sideways, compare the asset's length axis with local +X. Alignment follows the tangent in Y-axis quarter turns.",
        "curve-circle",
    ),
    "Curve to points": Card(
        "curve-to-points", "Mark equally spaced stations", "Curve line → Curve to points → Instance",
        "Set up an X-axis line from 0 to 12. Use Spacing 4 and Start offset 1. Instance a marker block at the points and check for markers at X = 1, 5, and 9.",
        "If small spacing yields fewer coordinates than expected, neighboring samples may round to the same block coordinate and be deduplicated.",
        "instance",
    ),
    "Curve to blocks": Card(
        "curve-to-blocks", "Build a continuous outline", "Curve circle → Curve to blocks → Output",
        "Choose a horizontal full circle with radius 8. Select stone bricks on Curve to blocks and connect Output. Compare the block outline with the flagged green curve guide.",
        "If the guide shows but the outline is missing from the final assembly, check that Output receives Geometry from Curve to blocks.",
        "curve-circle",
    ),
    "Switch": Card(
        "switch", "Preview two roof variants", "Two roof shapes → Switch → Output",
        "Keep Geometry as the Switch type. Wire a Box roof to Input 0 and a Dome roof to Input 1. Set Select input to 0 and then 1 to compare the two designs.",
        "If selection produces an empty preview, check that the selected zero-based input has a connected roof.",
        "value",
    ),
    "Assembly": Card(
        "assembly", "Create a reusable post module", "Integer → Assembly → Output",
        "Inside Assembly, add a Number input named Height and wire it to Y on Combine XYZ. Set X and Z to 1, feed the vector to a Box's Size, and connect the Box to the subnet Output. Return to the parent and change Height to resize the post.",
        "If Height is missing on the parent, verify that the input node is inside the Assembly and inspect its port name.",
        "subnet-input-nodes",
    ),
    "Repeat": Card(
        "repeat", "Build a progressively taller row", "Repeat Index → height and position → Repeat → Output",
        "Inside Repeat, add 1 to Index for a column's height and multiply Index by 3 for its X offset. Use Combine XYZ to form Size and Offset. Wire the transformed column to the body Output. With Count 4 and feedback off, preview four columns of heights 1 through 4.",
        "If only the last column appears, check Feed back each iteration and confirm that the body reads Index when computing the X offset.",
        "subnet-input-nodes",
    ),
    "Subnet Input Nodes": Card(
        "subnet-input-nodes", "Expose the asset controls of a subnet", "Parent sockets → subnet inputs → body Output",
        "Use Geometry input for an asset, Number or Integer input for Count, and Vector input for Step, then wire them to an Array in the subnet. For a placement module, pass Points to Instance or pass Curve to Instance on curve. Surface input can feed Scatter and Block state input can feed a Block generator.",
        "If a Repeat body input is absent on the parent, check whether it is designated as Index. For remaining sockets, check the matching type and local defaults.",
        "assembly",
    ),
    "Source": Card(
        "source", "Place an external assembly asset", "Source → Transform → Output",
        "Save a shelf as a `.lasm` file and select it from Assets → Sources in another saved assembly. Connect Source to Transform and translate it before wiring Output.",
        "If the asset disappears after moving the parent file, check Asset path. It resolves relative to the containing assembly.",
        "transform",
    ),
    "Output": Card(
        "output", "Publish the intended result", "Array → Output",
        "Preview a single shelf row, then connect the complete array to the root Geometry input. Compare the row preview with Preview output before saving.",
        "If only one row is published, trace the final wire. An intermediate display flag can show a different stage.",
        "array",
    ),
}


def reference_sections(source):
    sections = {}
    headings = list(re.finditer(r"^##(#{0,1}) (.+)$", source, re.MULTILINE))
    ends = [heading.start() for heading in headings[1:]] + [len(source)]
    for heading, end in zip(headings, ends):
        if heading.group(1):
            body = source[heading.end():end].strip()
            sections[heading.group(2)] = body.removesuffix("\n---").rstrip()
    return sections


def main():
    root = Path(__file__).resolve().parent
    sections = reference_sections((root / "docs/reference/nodes.md").read_text(encoding="utf-8"))
    missing = sections.keys() - CARDS.keys()
    stale = CARDS.keys() - sections.keys()
    if missing or stale:
        raise ValueError(f"Node card coverage mismatch. Missing: {sorted(missing)}. Stale: {sorted(stale)}.")

    titles_by_slug = {card.slug: title for title, card in CARDS.items()}
    missing_links = {card.related for card in CARDS.values()} - titles_by_slug.keys()
    if len(titles_by_slug) != len(CARDS) or missing_links:
        raise ValueError("Check for duplicate node URLs or missing related node targets.")

    for title, card in CARDS.items():
        related_title = titles_by_slug[card.related]
        page = f"""# {title}

## {card.goal}

**{card.graph}**

{card.recipe}

**Troubleshooting.** {card.troubleshooting}

## Ports and defaults

{sections[title]}

[Related node · {related_title}]({card.related}.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
"""
        (root / "handbook/nodes" / f"{card.slug}.md").write_text(page, encoding="utf-8", newline="\n")


if __name__ == "__main__":
    main()
