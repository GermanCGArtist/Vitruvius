"""Shared Vitruvius asset build, CLI, QA, and install helpers.

Replaces duplicated boilerplate across per-asset `tools-dev/{build,install,verify}.py` scripts.
Environment variables (all optional, with sensible local fallbacks):
  - `VITRUVIUS_JAVA`: path to Java 25 executable (falls back to `JAVA_HOME/bin/java[.exe]` or `java`)
  - `VITRUVIUS_PROFILE_DIR`: path to Minecraft profile directory containing `liskov/local/schematics`
  - `VITRUVIUS_SCHEMATICS_DIR`: direct override for the schematics directory
"""
from __future__ import annotations

import json
import os
import re
import shutil
import subprocess
import time
import uuid
from pathlib import Path
from typing import Iterable

REPO_ROOT = Path(__file__).resolve().parents[1]
HWY_DIR = REPO_ROOT / "highway"


def find_java() -> Path:
    """Resolve Java 25 executable without hardcoding a specific launcher profile."""
    explicit = os.environ.get("VITRUVIUS_JAVA")
    if explicit:
        return Path(explicit)
    java_home = os.environ.get("JAVA_HOME")
    if java_home:
        for exe in ("java.exe", "java"):
            candidate = Path(java_home) / "bin" / exe
            if candidate.is_file():
                return candidate
    appdata = os.environ.get("APPDATA")
    if appdata:
        matches = sorted((Path(appdata) / "ModrinthApp/meta/java_versions").glob("zulu25*/bin/java.exe"))
        if matches:
            return matches[-1]
    which = shutil.which("java")
    if which:
        return Path(which)
    raise RuntimeError("Java executable not found. Set JAVA_HOME or VITRUVIUS_JAVA.")


def find_schematics_dir() -> Path:
    """Resolve the Vitruvius/Liskov schematics folder via env vars or default local layout."""
    explicit = os.environ.get("VITRUVIUS_SCHEMATICS_DIR")
    if explicit:
        return Path(explicit)
    profile = os.environ.get("VITRUVIUS_PROFILE_DIR")
    if profile:
        return Path(profile) / "liskov/local/schematics"
    appdata = os.environ.get("APPDATA")
    if appdata:
        candidate = Path(appdata) / "ModrinthApp/profiles/Bestes_projekt_1.26.3/liskov/local/schematics"
        if candidate.exists():
            return candidate
    raise RuntimeError("Schematics dir not found. Set VITRUVIUS_SCHEMATICS_DIR or VITRUVIUS_PROFILE_DIR.")


def run_cli(*args: object, root: Path = REPO_ROOT, require_blocks: bool = True) -> tuple[str, str]:
    """Run Vitruvius WorkbenchCli headlessly (uses fast tmp/cli.args if present, else Gradle)."""
    cli_args = root / "tmp/cli.args"
    if cli_args.exists():
        java = find_java()
        cmd = [str(java), "-Xmx3G", "@tmp/cli.args", *[str(a) for a in args]]
        env = {**os.environ, "JAVA_HOME": str(java.parents[1])}
    else:
        gradlew = "gradlew.bat" if os.name == "nt" else "./gradlew"
        arg_str = " ".join(f'"{a}"' if " " in str(a) else str(a) for a in args)
        cmd = [str(root / gradlew), "-q", "workbenchCli", "-x", "compileJava", "-x", "processResources", f"--args={arg_str}"]
        env = dict(os.environ)

    proc = subprocess.run(cmd, cwd=str(root), env=env, capture_output=True, encoding="utf8", errors="replace")
    output = proc.stdout + proc.stderr
    if proc.returncode != 0 or (require_blocks and "blocks=" not in output):
        raise RuntimeError(f"WorkbenchCli failed (rc={proc.returncode}):\n{output[-1500:]}")
    match = re.search(r"(?:blocks=|OK:|LINT |MATRIX ).+", output)
    return (match[0] if match else output.strip().splitlines()[-1] if output.strip() else ""), output


def format_ports(prefix: str, num_controls: dict, block_controls: dict, *, include_cutaway: bool = True, curve_port: str | None = None) -> list[str]:
    """Emit standardized VGS top-level or subnet input declarations."""
    lines: list[str] = []
    if curve_port:
        lines.append(curve_port)
    for k, (_py_type, label, val, lo, hi, folder, unit, tip, widget, choices) in num_controls.items():
        s = (
            f'{prefix}{k} = number_input name="{label}" integer=true value={val} '
            f'paramUi.min={lo} paramUi.max={hi} paramUi.step=1 paramUi.folder="{folder}"'
        )
        if unit:
            s += f' paramUi.unit="{unit}"'
        if widget and widget != "SLIDER":
            s += f" paramUi.widget={widget}"
        if choices:
            s += " paramUi.choices=" + json.dumps(choices)
        if tip:
            s += f' paramUi.tooltip="{tip}"'
        lines.append(s)
    if include_cutaway and prefix == "top_":
        lines.append(
            'top_cutaway = number_input name="Cutaway_Mode" integer=true value=0 '
            'paramUi.min=0 paramUi.max=3 paramUi.step=1 paramUi.folder="Earthworks" '
            'paramUi.widget=CHOICE paramUi.choices=["ON","CUTAWAY_ONLY","WIREFRAME","OFF"] '
            'paramUi.tooltip="Heavymatic terrain cutaway display mode."'
        )
    for k, (label, blk, folder, tip) in block_controls.items():
        lines.append(
            f'{prefix}{k} = block_state_input name="{label}" block={blk} '
            f'paramUi.folder="{folder}" paramUi.tooltip="{tip}"'
        )
    return lines


def strip_python_comments_and_strings(src: str) -> str:
    """Best-effort strip of # comments and quoted literals before detecting referenced control names."""
    src = re.sub(r'"""[\s\S]*?"""|\'\'\'[\s\S]*?\'\'\'', " ", src)
    src = re.sub(r'"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'', " ", src)
    src = re.sub(r"#.*", "", src)
    return src


def used_controls(full_src: str, controls: dict) -> list[str]:
    """Return control keys referenced in code (ignoring comments and string literals)."""
    code = strip_python_comments_and_strings(full_src)
    return [k for k in controls if re.search(rf"\b{re.escape(k)}\b", code)]


def stamp_lasm(lasm_path: Path, display_name: str, namespace_key: str) -> tuple[str, bytes]:
    """Stamp deterministic asset UUID, revision, and exposed control IDs into a .lasm file."""
    obj = json.loads(lasm_path.read_bytes())
    ctrl_ids = [
        n["id"]
        for n in obj["graph"]["nodes"]
        if n.get("op") in ("NUMBER_INPUT", "BLOCK_STATE_INPUT", "CURVE_INPUT")
    ]
    uid = str(uuid.uuid5(uuid.NAMESPACE_URL, namespace_key))
    obj["name"] = display_name
    obj["asset"] = {
        "id": uid,
        "revision": int(time.time() * 1000),
        "server": False,
        "controls": ctrl_ids,
    }
    data = json.dumps(obj, indent=2).encode("utf8")
    return uid, data


def backup_file(src: Path, backup_root: Path, label: str = "install") -> Path | None:
    """Copy `src` into a timestamped backup directory if it exists."""
    if not src.exists():
        return None
    bdir = backup_root / f"{label}-{int(time.time())}"
    bdir.mkdir(parents=True, exist_ok=True)
    dst = bdir / src.name
    dst.write_bytes(src.read_bytes())
    return dst


def write_files_verified(files: dict[Path, bytes]) -> None:
    """Write every target file and verify byte-for-byte equality."""
    for dst, data in files.items():
        dst.parent.mkdir(parents=True, exist_ok=True)
        dst.write_bytes(data)
        if dst.read_bytes() != data:
            raise IOError(f"Verification failed after writing {dst}")


def register_open_project(session_file: Path, world_key: str, proj_dir: Path, *, set_active: bool = True) -> None:
    """Atomically register `proj_dir` inside editor-session.json."""
    if not session_file.exists():
        return
    settings = json.loads(session_file.read_text(encoding="utf8"))
    world = settings.setdefault("worlds", {}).setdefault(world_key, {"open": []})
    proj_str = str(proj_dir)
    if proj_str not in world.setdefault("open", []):
        world["open"].append(proj_str)
    if set_active:
        world["active"] = proj_str
    tmp = session_file.with_suffix(".pipeline.tmp")
    tmp.write_text(json.dumps(settings, indent=2), encoding="utf8")
    tmp.replace(session_file)


def lint_asset(path: Path, *, structural: bool = True, strict: bool = False) -> tuple[str, str]:
    """Run AssetQaLinter via WorkbenchCli on a .vgs or .lasm file."""
    args: list[object] = ["lint", path]
    if structural:
        args.append("--structural")
    if strict:
        args.append("--strict")
    return run_cli(*args, require_blocks=False)


def matrix_asset(path: Path, config_path: Path | None = None, out_dir: Path | None = None, *, structural: bool = True) -> tuple[str, str]:
    """Run MatrixRunner via WorkbenchCli on a .vgs or .lasm file."""
    args: list[object] = ["matrix", path]
    if config_path is not None:
        args.extend(["--config", config_path])
    if out_dir is not None:
        args.extend(["--out", out_dir])
    if structural:
        args.append("--structural")
    return run_cli(*args, require_blocks=False)


def iter_default_highway_assets(hwy_dir: Path = HWY_DIR) -> Iterable[Path]:
    """Yield canonical compiled .lasm assets in highway/."""
    if not hwy_dir.is_dir():
        return []
    return sorted(hwy_dir.glob("*.lasm"))
