# Share a project with other builders

Use two players and a disposable project on a server with Liskov. Both players need Liskov and Vitruvius on their clients. Give the project two distinctly named objects so each person can work on a different one.

## Share and check permissions

1. Open the project in the editor and choose **Project → Share on this server** or **Share** in Properties. Vitruvius creates a copy under `Projects/<name>/` on the server drive and switches your editor to it.
2. Ask the second player to use **Open project… → Shared projects (server drive)**. Check that both players see the same two object names.
3. The person who shared the project starts as its admin. To let the second player contribute, open Liskov Explorer with **F8** and grant **EDIT** in **Sharing**. Confirm that the second player can push a small change.

## Merge two changes

1. Agree who owns each object for this exercise. Each player moves their assigned object by a different offset.
2. With **Auto** enabled, changes push about two seconds after editing stops. With **Auto** disabled, use **Push** on the toolbar. Use **Ctrl+S** to record a named version.
3. Wait for the merge and compare the positions shown on both clients. Changes to different objects merge. When two players edit the same object, one version wins on both clients. If an edit conflicts with a deletion, the edit wins.
4. Open **F8** and inspect the versions of the server copy's `project.vproj`. In this disposable project, restore a previous version and check that the restored state arrives on both clients. **Ctrl+Z** in the editor applies to your own edits.

## Diagnose a collaboration problem

| Symptom | Check |
|---|---|
| The other player cannot find the project | Verify they are on the same Liskov server and opening the server drive. |
| Push is refused | Read the toast, then check **EDIT** permission and any Liskov lock. Refused pushes retry periodically. |
| Edits appear only on one client | Check **Auto** or the pending **Push** indicator and confirm both clients have the shared copy open. |
| Hologram visibility differs | Visibility and world binding are per player. Check the relevant local settings. |

**Practice.** Use **Stop sharing (edit a local copy)** on the disposable project and move one object locally. The other player should still see the previous shared placement. Open the shared project again to resume collaboration.

[Sharing reference](https://github.com/GermanCGArtist/Vitruvius/blob/docs/handbook-masterplan/docs/user-guide/editor.md#sharing-on-a-server)
