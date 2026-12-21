# Plan materials for a build

Use a small saved project with an array and a loaded build site. You will make a shopping list for one part of the project, then check how it changes as you build.

## Count the right scope

1. In **Scene**, right-click the project and choose **Show requirements…**. Turn off **Only what is not built yet** to see the total.
2. Open **Show requirements…** for a single folder, assembly or selection. Use this scope to plan one shipment or one player's part of the build.
3. Read the quantity per item, the stacks, the split into shulker boxes, stacks and loose items, and the amount you carry. A shulker box represents 27 stacks. Green in the carried column indicates that you have enough of that item.
4. Enable **Only what is not built yet**. With the build site loaded, place a few matching blocks in the world and compare the missing amount. The comparison uses the block type. Check block state separately when orientation matters.
5. Tick gathered items and save the project. Choose **Export to Excel** to create `Exports/<name> requirements.xlsx` in the schematics folder. The export has filters and a **Done** dropdown for tracking rows independently.

## Explain a surprising count

| What you see | What to check |
|---|---|
| More blocks than the source schematic contains | Counts include placed copies, including arrays, instances and linked assemblies. |
| Fewer than the sum of all source files | Hidden objects are excluded. The front object wins where solid blocks overlap. |
| Missing materials in a built section | Unloaded chunks count as missing. Bring the player close enough to load them and compare again. |
| An upside-down stair counts as built | The materials comparison checks block type. Inspect block state in the diff overlay. |

**Practice.** Count an array of three identical segments with gaps, then check one equivalent single segment. In total mode the first count should be triple for each material. Add an overlap and check how trimming changes the total.

[Requirements reference](https://github.com/GermanCGArtist/Vitruvius/blob/docs/handbook-masterplan/docs/user-guide/editor.md#planning-what-a-build-needs)
