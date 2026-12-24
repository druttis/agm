"""Prepare pinned sources without running any third-party build script."""
from pathlib import Path
import os
import subprocess
import xml.etree.ElementTree as ET


def prepare(root, manifest="corpus38.txt"):
    root.mkdir(exist_ok=True, parents=True)
    for line in Path(__file__).with_name(manifest).read_text().splitlines():
        if not line.startswith("# "):
            continue
        _, repo, revision = line.split()
        path = root / repo.split("/")[1]
        if not path.exists():
            subprocess.run(["git", "init", "-q", str(path)], check=True)
            subprocess.run(["git", "-C", str(path), "fetch", "--depth=1",
                            "https://github.com/" + repo + ".git", revision], check=True)
            subprocess.run(["git", "-C", str(path), "checkout", "--detach", revision], check=True)
        for args, expected in [(["rev-parse", "HEAD"], revision), (["status", "--porcelain"], "")]:
            actual = subprocess.check_output(["git", "-C", str(path), *args], text=True)
            if actual.strip() != expected:
                raise ValueError(f"Unexpected revision or changes in {path}")
    if manifest == "corpus38.txt":
        rocket(root)


def rocket(root):
    """Emit the four NASM tables used by Fluxerator's Minirocket player."""
    tracks = ET.parse(root / "fluxerator/data/syncs.rocket").find("tracks")
    first, last = int(tracks.get("startRow")), int(tracks.get("endRow"))
    keys, starts, names = [], [], ["ROW"]
    for track in tracks.findall("track"):
        names.append(track.get("name").upper().replace("#", "_"))
        points = sorted(((int(p.get("row")), float(p.get("value")), int(p.get("interpolation")))
                         for p in track.findall("key") if first <= int(p.get("row")) <= last),
                        key=lambda point: point[0])
        if not points or points[0][0] > first:
            points.insert(0, (first, points[0][1] if points else 0, 0))
        starts.append(len(keys))
        for i, (row, value, mode) in enumerate(points):
            final = i == len(points) - 1
            keys.append((32767 if final else points[i + 1][0] - row,
                         max(-32768, min(32767, round(value * 256))), 0 if final else mode))
    names.extend(f"ENV_{i}" for i in range(14))
    lines = [f"numtracks equ {len(starts)}"]
    lines.extend(f"%define {name} {i}" for i, name in enumerate(names))
    for section, label, op, data in [
            ("rktracks", "track", "dw", starts), ("rkrows", "row", "dw", [k[0] for k in keys]),
            ("rkvalue", "value", "dw", [k[1] for k in keys] + [0]),
            ("rktypes", "type", "db", [k[2] for k in keys])]:
        lines.extend([f"section .{section} data align=1", label + "_data:"])
        lines.extend(op + " " + ",".join(map(str, data[i:i+48])) for i in range(0, len(data), 48))
    (root / "minirocket.inc").write_text("\n".join(lines) + "\n", encoding="ascii")


if __name__ == "__main__":
    if os.environ.get("AGM_CORPUS"):
        prepare(Path(os.environ["AGM_CORPUS"]).resolve())
    elif not os.environ.get("AGM_DEMOS"):
        raise SystemExit("Set AGM_CORPUS or AGM_DEMOS")
    if os.environ.get("AGM_DEMOS"):
        prepare(Path(os.environ["AGM_DEMOS"]).resolve(), "demos.txt")
