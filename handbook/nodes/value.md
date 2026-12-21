# Value / Integer

## Control two repeat counts together

**Integer → two Array count sockets**

Wire an Integer set to 3 to the Count of two Arrays chained along X and Z. Use steps wider than the asset on each axis. Changing the Integer to 4 gives a four-by-four grid of 16 copies.

**Troubleshooting.** A wired Count follows its upstream value. Change the Integer to update both Arrays.

## Ports and defaults

- **Op:** `NUMBER`
- **Output:** `Number`

Outputs a constant or referenced number. Available in `Shift A → Input` as **Value** (Float) or **Integer**.

**Parameters:**
- **Type**: `Float` or `Integer`. Integer mode rounds to whole numbers and displays an integer field.
- **Value**: Numeric value (default `1`). Supports relative references and expressions.

[Related node · Array](array.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
