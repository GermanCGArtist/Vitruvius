# Source

## Place an external assembly asset

**Source → Transform → Output**

Save a shelf as a `.lasm` file and select it from Assets → Sources in another saved assembly. Connect Source to Transform and translate it before wiring Output.

**Troubleshooting.** If the asset disappears after moving the parent file, check Asset path. It resolves relative to the containing assembly.

## Ports and defaults

- **Op:** `SOURCE`
- **Output:** `Geometry`

Loads an external `.litematic`, `.lasm`, saved capture, or Heavymatic preset from **Assets → Sources**.

**Parameters:**
- **Asset path**: Relative path to the source file (resolved relative to the containing `.lasm` file).
- **Enter assembly**: Shown when **Asset path** ends with `.lasm` to open the linked assembly.

[Related node · Transform](transform.md) · [Practice in the Academy](../academy.md)

Port data comes from the repository’s alpha.84 reference. Recheck defaults on alpha.109 before relying on them.
