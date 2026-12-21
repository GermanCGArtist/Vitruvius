# Shape generator

Open Windows → Assembly workbench → Shape Generator → Open sketch and palette editor. Use Add procedural shape node in the same menu to drive a shape from the assembly network. Each side can be 1–256 blocks. The viewport updates as you edit, and handles resize the object.

## Choose a shape

| Shape | Main controls |
|---|---|
| Box / Plane / Frame | Solid box, flat plane normal to Axis, or twelve edges with Thickness |
| Ellipsoid / Dome | Box dimensions determine the ellipsoid; Dome uses the upper half along Axis |
| Cylinder / Tube | Axis controls length; Tube has open ends and Wall width |
| Cone / Pyramid | Base at the low end; set top diameter or top size to zero for a point |
| Torus / Arch | Ring or half ring, with tube diameter or arch width |
| Grid | Spacing and Line width; use size 1 along Axis for a flat grid |
| Custom 2D | Draw a sketch and set Depth and Extrude along |

## Set materials

Outline controls the shell, Fill controls the interior, and Thickness sets the shell width. Leave Fill empty for a hollow shape. Enter block names such as `stone` or `oak_log[axis=x]`. Use `60%stone_bricks,40%andesite` for a weighted mix. Hand adds the main-hand block. Unknown block names prevent generation until corrected.

| Mode | Pattern |
|---|---|
| Single | First block |
| Mix | Weighted random choice; Seed fixes it and Dice rolls a new seed |
| Checker | Alternating cells sized by Cell X/Y/Z |
| Stripes | Bands of Width along Axis |
| Gradient | Equal bands along Axis; Dither blends edges |
| Diagonal | Bands along x + z, useful with Axis Y |
| Brick | Cells shifted by half on alternating rows; second block is mortar |

## Draw and save

For Custom 2D, open the sketchpad. Brush, Eraser, Select, Fill and Pick edit pixels. Shift + drag selects a box, Ctrl adds to the selection, and middle drag pans. A completed stroke is one undo step.

Select Schematic or a registered output in Output. Choose the save folder and use Save schematic file to write a .litematic copy. The scene object remains available for transforms, arrays and Boolean cuts. The generator remembers its last settings in shapes.json.

[Source shape guide](https://github.com/GermanCGArtist/Vitruvius/blob/docs/handbook-masterplan/docs/user-guide/shape-generator.md)
