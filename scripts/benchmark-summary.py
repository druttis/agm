"""Summarize AsmCorpusTest measurements from the project root."""
import csv
from pathlib import Path


def summary(name, rows):
    raw = sum(int(row["rawBytes"]) for row in rows)
    packed = sum(int(row["deflateBytes"]) for row in rows)
    larger = sum(int(row["savedBytes"]) < 0 for row in rows)
    measured = [row for row in rows if row["preview"] != "-"]
    before = after = 0
    for row in measured:
        start, end = map(int, row["payload"].split(" -> "))
        if start != int(row["rawBytes"]) or (start != end and row["verification"] != "PROVED"):
            raise ValueError(row["source"])
        before += start
        after += end
    return (f"| {name} | {len(rows)} | {raw} | {packed} | {raw-packed} | "
            f"{100*(raw-packed)/raw:.2f}% | {larger} | {len(measured)} | {before} | {after} |")


def main():
    with Path("build/corpus38.tsv").open(encoding="utf-8", newline="") as source:
        rows = list(csv.DictReader(source, delimiter="\t"))
    projects = {}
    for row in rows:
        projects.setdefault(row["source"].split("/")[0], []).append(row)
    lines = [
        "# NASM-benchmark",
        "",
        "Byte per fil summerade per projekt. DEFLATE nivå 9, separat ström per fil.",
        "AGM före och efter omfattar endast filer med slutförd strikt SIZE-förhandsgranskning.",
        "",
        "| Projekt | Filer | Råa byte | DEFLATE | Sparat | Minskning | Större filer | AGM-filer | AGM före | AGM efter |",
        "|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|",
        *(summary(name, group) for name, group in projects.items()),
        summary("Totalt", rows),
    ]
    report = "\n".join(lines) + "\n"
    Path("build/benchmark38.md").write_text(report, encoding="utf-8")
    print(report)


if __name__ == "__main__":
    main()
