# Workbench cookbook

## How do I space blocks along a curve?

Draw a [Curve](../nodes/curve.md). Use **Curve to points** to inspect the sampling positions before connecting the repeated geometry. Start with a straight segment so uneven spacing is easy to spot. Then add a bend and inspect the inside corner for overlapping posts. For a continuous line of blocks, try **Curve to blocks** instead.

## How do I make the height depend on the width?

Start with an Integer set to 5. Route it to Multiply and set the second factor to 2. Use Combine XYZ to feed the original value to X and Z and the product to Y. Connect that vector to a Box’s Size. At 5 the box should measure 5 × 10 × 5. Change the Integer to 7 and check for 7 × 14 × 7. If one side stays fixed, trace that component back to the original Integer.

## How do I make a mirrored entrance?

Create one side first. Make an independent branch through Transform, rotate 180° around Y with the post centred on Z = 0 and [merge](../nodes/merge.md) both branches. A post at the mirror plane can occupy the same position twice. Offset the source away from the plane before reflecting it. Use different temporary materials to see which branch wins where blocks coincide.

## How do I keep a gap when the size changes?

Use Bounds to read the width of the **whole** module. Add the desired air gap and use that result as the X component of the [Array](../nodes/array.md) step. Test three copies of a five-wide module with a gap of two. Their starts should be 0, 7 and 14. Widen it to six. The starts should move to 0, 8 and 16.

## How do I find the first broken connection?

Start at Output. Preview each upstream geometry branch individually. Check data types before changing values. If an intermediate result exists but the final assembly is empty, check the selected branch of Switch, any mask on Merge and the terminal wire. Save a working copy before replacing several connections.
