# Assembly

## Create a reusable post module

**Integer → Assembly → Output**

Inside Assembly, add a Number input named Height and wire it to Y on Combine XYZ. Set X and Z to 1, feed the vector to a Box's Size, and connect the Box to the subnet Output. Return to the parent and change Height to resize the post.

**Troubleshooting.** If Height is missing on the parent, verify that the input node is inside the Assembly and inspect its port name.

## Ports and defaults

- **Op:** `ASSEMBLY`
- **Output:** `Geometry`

A nested sub-graph (subnet). Double-click or press **Tab** to enter and edit its internal nodes; press **Tab** or **Ctrl Tab** to return to the parent graph.

- **Dynamic sockets:** Every `* input` node inside the subnet becomes an input socket on the `Assembly` node.
- **Save to group library:** Exports the subnet as a reusable `.lasm` group asset under **Assets → Groups**.

[Related node · Subnet Input Nodes](subnet-input-nodes.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
