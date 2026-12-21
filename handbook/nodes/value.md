# Value / Integer

## Control several counts

**Integer → Array count**

Set Integer to 3. Wire it to two Array count inputs. Increase it to 4 and compare both outputs. A four-by-four grid has 16 positions before overlaps.

**Troubleshooting.** A wired count follows its upstream value. Change the Integer instead of the local field.

## Ports and defaults

- **Op:** `NUMBER`
- **Output:** `Number`

Outputs a constant or referenced number. Available in `Shift A → Input` as **Value** (Float) or **Integer**.

**Parameters:**
- **Type**: `Float` or `Integer`. Integer mode rounds to whole numbers and displays an integer field.
- **Value**: Numeric value (default `1`). Supports relative references and expressions.

[Related node](array.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
