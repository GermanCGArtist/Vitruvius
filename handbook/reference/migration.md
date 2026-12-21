# Migrate an existing installation

## Prepare

Back up your game directory's schematics and configuration folders. For Minecraft 26.3 the repository specifies Java 25, Fabric Loader 0.19.3 or newer, Fabric API and Liskov 0.4.0+mc26.3 or newer. Install the matching Vitruvius 2.0 jar. Remove standalone Heavymatica and avoid installing 1.x alongside 2.0 because both use the same mod id. Litematica and malilib are no longer required.

## First launch

1. Start the game with Liskov. Its first startup copies legacy schematics/, config/heavymatica/ and config/vitruvius/ into the local drive. The originals remain as backups.
2. Enter each world you use. On first startup in that world, the editor converts placements and folders into Loose objects stored in editor-loose/<world>.lasm.
3. Press F6 and inspect the Scene tree. A 1.x array's copies become separate objects because arrays.json is not read. Rebuild an Array modifier if you want a single repeated object.
4. Save with Ctrl + S and inspect the saved project using F8. Liskov records a restorable version on each save.

## Check existing projects

Older project.json files still open. New projects use project.vproj. Confirm positions, rotations, visibility and links before retiring any backup. Missing mod object types appear as grey MOD nodes and retain their data. Reinstall the owning mod to restore the type.

If a linked assembly is missing, check its path relative to the linking project and keep its associated files together. For a test, work on a copy of the project folder.

[Source installation and migration notes](https://github.com/GermanCGArtist/Vitruvius/blob/docs/handbook-masterplan/README.md) · [File formats](settings.md)
