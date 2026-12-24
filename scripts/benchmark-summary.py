"""Summarize AsmCorpusTest measurements from the project root."""
import csv
import re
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
    local_report(rows)


def local_report(rows):
    baseline = Path(__file__).with_name("baseline39.tsv")
    with baseline.open(encoding="utf-8", newline="") as stream:
        sizes = {r["source"]: int(r["rawBytes"]) for r in csv.DictReader(stream, delimiter="\t")}
    if len(sizes) != 33 or sum(sizes.values()) != 34607:
        raise ValueError("Invalid phase 39 baseline")
    files = {r["source"]: r for r in rows}
    lines = ["# AGM SIZE", "", "Samma 33 filer som i fas 39. Alla storlekar i byte.",
             "Lokala bevis förutsätter flyttbar kod, symboliska ingångar och ingen inspektion av kodbyte.",
             "", "| Fil | Före | Strikt | Lokalt | Sparat lokalt | Regel |",
             "|---|---:|---:|---:|---:|---|"]
    groups = {}
    rules = {}
    counts = [0, 0, 0]
    for name, before in sizes.items():
        row = files[name]
        if before != int(row["rawBytes"]) or row["preview"] == "-" or row["localBytes"] == "-":
            raise ValueError(f"Missing or changed baseline for {name}")
        strict = int(row["payload"].split(" -> ")[1])
        local = int(row["localBytes"])
        delta = before - local
        counts[0 if delta > 0 else 1 if delta == 0 else 2] += 1
        hits = re.findall(r"([a-z0-9-]+) total saved ([0-9]+) bytes", row["localRules"])
        if sum(int(n) for _, n in hits) != delta:
            raise ValueError(f"Rule totals differ for {name}")
        for rule, n in hits:
            rules[rule] = rules.get(rule, 0) + int(n)
        desc = ", ".join(f"{rule} ({n})" for rule, n in hits)
        lines.append(f"| {name} | {before} | {strict} | {local} | {delta} | {desc} |")
        for group in (name.split("/")[0], "Totalt"):
            totals = groups.setdefault(group, [0, 0, 0, 0])
            for i, n in enumerate((before, strict, local, delta)):
                totals[i] += n
    table_end = len(lines)
    groups["Totalt"] = groups.pop("Totalt")
    for name, totals in groups.items():
        lines.append(f"| **{name}** | " + " | ".join(map(str, totals)) + " | |")
    lines.extend(["", f"Lokalt blev {counts[0]} mindre, {counts[1]} oförändrade och {counts[2]} större.",
                  f"Utanför referensgruppen saknar {sum(r['preview'] == '-' for r in rows)} filer strikt mätning.", ""])
    lines.extend(f"- {rule} sparade {n} byte" for rule, n in sorted(rules.items()))
    Path("build/benchmark40.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("\n".join(lines[table_end:]))


if __name__ == "__main__":
    main()
