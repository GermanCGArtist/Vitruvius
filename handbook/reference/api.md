# Mod API

The Java package is `dev.vitruvius.api`. The branch reference reports API_VERSION 4. Compile against the mod jar, declare the `vitruvius` dependency in fabric.mod.json, and call the API on the client thread. Check the installed mod and API version before using optional features.

```java
if (FabricLoader.getInstance().isModLoaded("vitruvius")) {
    if (VitruviusApi.API_VERSION >= 4) {
        var tree = VitruviusApi.sceneTree();
    }
}
```

| API version | Capability |
|---|---|
| 1 | List entries and folder actions |
| 2 | Shape outputs and scene object types |
| 3 | External object creation and updates |
| 4 | Scene graph metadata, selection and lazy resolution |

## Register and inspect

Register a SceneObjectType with `registerObjectType` at client startup. Supply a permanent namespaced id, display name, JSON defaults, nonempty local bounds, outline rendering and a properties UI. The editor provides transforms, duplication, undo and array modifiers. Scene object types do not change schematic blocks or participate in Boolean operations.

```java
for (var object : VitruviusApi.objectsOfType("example:area")) {
    if (object.hidden()) continue;
    // Read object.data() and object.world() for each placed copy.
}
```

Each view includes the copy's world transform and a deep copy of its data. Request fresh views each tick as needed. The API returns an empty list when no editor session exists. Rendering callbacks run for each visible copy, so keep them inexpensive. Bounds use an exclusive maximum.

## Integrate with a scene

Use `editorReady()` before adding an external object. `addObject(typeId, name, data, x, y, z)` adds it to Loose and returns a UUID. Other bridge operations include `objectExists`, `setObjectPose`, `setObjectData` and `removeObject`. These bridge operations do not create undo steps.

For browsing, check `sceneAvailable()`, then use `sceneTree()`, `selectedNodeIds()` or `nodeFingerprint(id)`. Call `resolveNodes(ids)` for the specific nodes whose placement descriptors or transformed external boxes you need. Scene browsing does not load schematic block data.

## Other extension points

- `registerShapeOutput` adds a generator output with a preview and create action.
- `registerListEntries` supplies placement-list rows. Call `refreshList()` after changes.
- `registerFolderAction` adds a folder action with the folder's entry ids.
- `registerSelectionAction` adds an action for a scene object type.

Treat type and entry ids as permanent. Renaming a type leaves saved objects displayed as grey MOD nodes.

[Source API reference](https://github.com/GermanCGArtist/Vitruvius/blob/docs/handbook-masterplan/docs/reference/api.md) · [Scene object API](https://github.com/GermanCGArtist/Vitruvius/blob/docs/handbook-masterplan/docs/editor-2.0/API-v2.md)
