"""Install DiamondFlex into the local Vitruvius Assets library and open it in the active sp:New World scene."""
from pathlib import Path
import json, os, sys, time, uuid
from build import run_cli, D, ROOT, HWY_DIR, STAGE_DIR

S = Path(os.environ["APPDATA"]) / "ModrinthApp/profiles/Bestes_projekt_1.26.3/liskov/local/schematics"
SESSION = S.parent / "vitruvius/config/editor-session.json"
LASM_SRC = HWY_DIR / "DiamondFlex.lasm"
VGS_SRC = HWY_DIR / "DiamondFlex.vgs"
PREVIEW_SRC = STAGE_DIR / "preview.png"

# Stamp asset metadata (stable UUID, revision, exposed control IDs)
obj = json.loads(LASM_SRC.read_bytes())
ctrl_ids = [
    n["id"]
    for n in obj["graph"]["nodes"]
    if n.get("op") in ("NUMBER_INPUT", "BLOCK_STATE_INPUT", "CURVE_INPUT")
]
uid = str(uuid.uuid5(uuid.NAMESPACE_URL, "vitruvius/diamond/DiamondFlex"))
obj["name"] = "Diamond Flex"
obj["asset"] = {
    "id": uid,
    "revision": int(time.time() * 1000),
    "server": False,
    "controls": ctrl_ids,
}

release_dir = D.parent / "release" / uid
release_dir.mkdir(parents=True, exist_ok=True)
asset_file = release_dir / "asset.lasm"
asset_bytes = json.dumps(obj, indent=2).encode("utf8")
asset_file.write_bytes(asset_bytes)

# Verify the stamped asset via Workbench CLI before installing
eval_summary, _ = run_cli("eval", asset_file)
print("Stamped asset.lasm verified:", eval_summary)

# Place 620 blocks west of Inntal Flex (-2240, 56, -690) on the highway showcase row
pos = [-2860, 56, -690]
proj_dir = S / "Projects" / "Diamond Flex"
proj_id = str(uuid.uuid5(uuid.NAMESPACE_URL, "vitruvius/project/DiamondFlex"))
node = {
    "id": str(uuid.uuid5(uuid.NAMESPACE_URL, "vitruvius/node/DiamondFlex")),
    "type": "assembly",
    "name": "DiamondFlex",
    "hidden": False,
    "transform": {"pos": pos, "rot": 0, "mirror": "none"},
    "front": 1,
    "mods": [],
    "source": {"type": "link", "path": "DiamondFlex.lasm"},
}
project = {
    "format": 1,
    "id": proj_id,
    "name": "Diamond Flex",
    "world": "sp:New World",
    "dim": "minecraft:overworld",
    "origin": pos,
    "sync": "local",
    "hidden": False,
    "nodes": [node],
}

library_dir = S / "Vitruvius Assets" / uid
files = {
    proj_dir / "DiamondFlex.lasm": asset_bytes,
    proj_dir / "project.vproj": json.dumps(project, indent=2).encode("utf8"),
    library_dir / "asset.lasm": asset_bytes,
    library_dir / "preview.png": PREVIEW_SRC.read_bytes(),
    S / "highway" / "DiamondFlex.lasm": asset_bytes,
    S / "highway" / "DiamondFlex.vgs": VGS_SRC.read_bytes(),
}

# Back up editor-session.json before updating
raw_session = SESSION.read_bytes()
backup_dir = D.parent / "backup" / f"install-{int(time.time())}"
backup_dir.mkdir(parents=True, exist_ok=True)
(backup_dir / "editor-session.json").write_bytes(raw_session)

# Write all installed files
for dst, data in files.items():
    dst.parent.mkdir(parents=True, exist_ok=True)
    dst.write_bytes(data)
    assert dst.read_bytes() == data

# Register in sp:New World open projects & set active
settings = json.loads(raw_session.decode("utf8"))
world = settings["worlds"]["sp:New World"]
proj_str = str(proj_dir)
if proj_str not in world["open"]:
    world["open"].append(proj_str)
world["active"] = proj_str

tmp = SESSION.with_suffix(".diamond.tmp")
tmp.write_text(json.dumps(settings, indent=2), encoding="utf8")
tmp.replace(SESSION)

# Verify installed copy via Workbench CLI
inst_summary, _ = run_cli("eval", library_dir / "asset.lasm")
print("Installed library asset verified:", inst_summary)
(D.parent / "installed.json").write_text(
    json.dumps({"files": [str(p) for p in files], "backup": str(backup_dir), "project": proj_str, "pos": pos}, indent=2),
    encoding="utf8",
)
print(f"Installed {len(files)} files into sp:New World at {pos}; backup at {backup_dir}")
