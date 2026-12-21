# Add / Subtract / Multiply / Divide

## Convert a width into a panel count

**Add → Subtract → Divide → Multiply**

Add two spans of 10 and 6 blocks. Subtract 4 for margins and divide by a panel width of 3 to get 4 panels. Multiply by 2 to count the fasteners for two per panel. Wire each result into the next node's A socket.

**Troubleshooting.** If Divide reports a socket error, check the wired or local value on B for zero. For Subtract and Divide, confirm the operand order.

## Ports and defaults

- **Ops:** `ADD`, `SUBTRACT`, `MULTIPLY`, `DIVIDE`
- **Output:** `Number`

Shorthand two-input arithmetic nodes (`a + b`, `a - b`, `a * b`, `a / b`). `Divide` reports a socket error on `b` if `b == 0`.

| Socket | Type | Default | Description |
|---|---|---|---|
| `a` | `Number` | `0` | Left operand. |
| `b` | `Number` | Node `Value` (`1`) | Right operand. |

[Related node · Math](math.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
