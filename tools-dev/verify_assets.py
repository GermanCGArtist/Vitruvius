"""Canonical asset verification & lint script for Vitruvius procedural assets.

Usage:
  python tools-dev/verify_assets.py [filter] [--lint] [--structural] [--strict]
"""
from __future__ import annotations

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from asset_pipeline import HWY_DIR, lint_asset, run_cli


def main(argv: list[str] | None = None) -> int:
    args = list(sys.argv[1:] if argv is None else argv)
    do_lint = "--lint" in args
    structural = "--structural" in args
    strict = "--strict" in args
    filters = [a for a in args if not a.startswith("--")]

    failed = 0
    for vgs in sorted(HWY_DIR.glob("*.vgs")):
        if filters and not any(f in vgs.name for f in filters):
            continue
        try:
            lasm = vgs.with_suffix(".lasm")
            summary, _ = run_cli("run", vgs, "--out", lasm, "--eval")
            print(f"OK   {vgs.stem}: {summary}", flush=True)
            if do_lint:
                lint_summary, _ = lint_asset(lasm, structural=structural, strict=strict)
                print(f"LINT {vgs.stem}: {lint_summary}", flush=True)
        except Exception as exc:
            failed += 1
            print(f"FAIL {vgs.stem}: {exc}", flush=True)
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main())
