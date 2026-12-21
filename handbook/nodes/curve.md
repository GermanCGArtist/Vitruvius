# Curve

## Draw a bent path with control points

**Curve → Curve to blocks → Output**

Enter control points (0, 0, 0), (6, 0, 0), and (6, 0, 4). Leave Smooth and Closed off to get two straight runs. Flag Curve to inspect the green guide, then wire it into Curve to blocks.

**Troubleshooting.** If the path joins its endpoints, clear Closed. If the corner bends, check Smooth.

## Ports and defaults

- **Op:** `CURVE`
- **Output:** `Curve`

Defines a custom 3D path from a list of control points (up to `4096` points).

**Parameters:**
- **Smooth**: Uses a Catmull-Rom spline instead of straight segments.
- **Closed**: Connects the last point back to the first.
- **Point list**: Edit coordinates, **Insert after**, **Remove**, or **Add point**.

[Related node · Curve to blocks](curve-to-blocks.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
