import argparse
import json
from pathlib import Path


def main():
    parser = argparse.ArgumentParser(description="Write a solid Heavymatic box at local (0,0,0).")
    parser.add_argument("--size", nargs=3, type=int, default=(31, 60, 128), metavar=("X", "Y", "Z"))
    parser.add_argument("--role", type=str.upper, default="DIG",
                        choices="DIG CLEAR FLOOD FILL PROTECT STAIRS CUSTOM".split())
    parser.add_argument("--out", type=Path, default=Path("Box.heavymatic"))
    args = parser.parse_args()
    if min(args.size) < 1:
        parser.error("Sizes must be positive.")
    box = [0, 0, 0] + [n - 1 for n in args.size]
    region = dict(name=args.out.stem, role=args.role, boxes=[box])
    try:
        with args.out.open("x", encoding="utf-8") as file:
            json.dump(dict(version=1, name=args.out.stem, regions=[region]), file, indent=2)
    except FileExistsError:
        parser.error("File exists. Choose a new filename with --out.")
    print(args.out.resolve())


if __name__ == "__main__":
    main()
