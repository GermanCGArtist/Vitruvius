# Filter points

## Thin a scatter

Connect Scatter and Noise. Compare threshold 0.2 with 0.8 in threshold mode. Use identical input points and instance a visible block on the survivors.

**Check your graph.** A higher threshold should never add points in threshold mode. Check whether probability mode is active.

## Declared ports

- Operation `FILTER_POINTS`
- Base output `POINTS`
- Socket keys points, field, threshold, seed

[All operations](../reference/operations.md) · [Cookbook](../field/cookbook.md)
