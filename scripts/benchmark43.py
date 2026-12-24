"""Link the phase 43 fixtures. No generated executable is ever started."""
import csv
import argparse
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile


BUILD = Path("build").resolve()
VC = Path(os.getenv("AGM_MSVC", r"C:\Program Files\Microsoft Visual Studio\18\Community\VC\Tools\MSVC\14.52.37025"))
SDK = Path(os.getenv("AGM_SDK", r"C:\Program Files (x86)\Windows Kits\10"))
VERSION = "10.0.26100.0"
REPEATS = 3
PROFILES = {"instant": ("INSTANT", 100, 2000), "slow": ("SLOW", 300, 9000)}


def tool(path, digest):
    path = path.resolve(strict=True)
    if hashlib.sha256(path.read_bytes()).hexdigest() != digest:
        raise ValueError(f"Unexpected tool version: {path}")
    return path


def run(work, *args):
    env = os.environ.copy()
    for key in ("CL", "_CL_", "INCLUDE", "LIB", "LIBPATH", "LINK", "_LINK_"):
        env.pop(key, None)
    with (work / "commands.log").open("a", encoding="utf-8") as log:
        print(subprocess.list2cmdline(args), file=log, flush=True)
        subprocess.run(args, cwd=work, env=env, stdout=log, stderr=subprocess.STDOUT,
                       timeout=180, check=True)


def compile_flux(work, corpus):
    # SYNC and CAPTURE are disabled. Reuse the track numbering from prepare-corpus.py.
    defines = {}
    for line in (corpus / "minirocket.inc").read_text().splitlines():
        if line.startswith("%define "):
            _, name, value = line.split()
            defines[name] = int(value)
    count = defines["ENV_0"] - 1
    defines.update(NUM_TRACKS=count, NUM_INSTR=14, NUM_SYNCS=count + 15)
    header = "".join(f"#define {k} {v}\n" for k, v in defines.items() if k.startswith("NUM_"))
    (work / "minirocket.h").write_text(header + 'extern "C" void __stdcall minirocket_sync(float,void*);\n')
    code = (corpus / "fluxerator/data/shader.frag").read_text(encoding="utf-8")
    syncs = "".join(f"const int {k} = {v};\n" for k, v in defines.items())
    code = code.replace("@XRES@", "1920").replace("@YRES@", "1080")
    lines = [syncs if line.strip().startswith("// SYNCS") else line for line in code.splitlines()]
    (work / "shader_sync.frag").write_text("\n".join(lines), encoding="utf-8")
    shader = tool(BUILD / "shader_minifier.exe",
                  "ce20b02877e2ae841f4b3e822d4f96913d4b57c94b3df7263cee15e3627b745f")
    run(work, shader, "-o", "shader.inl", "shader_sync.frag")
    includes = [work, VC / "include", *(SDK / "Include" / VERSION / x for x in ("ucrt", "shared", "um"))]
    source = corpus / "fluxerator/src"
    run(work, VC / "bin/Hostx64/x86/cl.exe", "/nologo", "/c", "/Os", "/O1", "/Ob1", "/Oi",
        "/Oy", "/GS-", "/arch:IA32", "/fp:fast", "/DXRES=1920", "/DYRES=1080", "/DNDEBUG",
        *("/I" + str(x) for x in includes), source / "main.cpp", source / "bitmap.cpp")


def link(work, project, linker, inputs, label, profile):
    libraries = ["kernel32", "user32", "gdi32", "opengl32", "winmm"]
    objects = list(inputs)
    if project == "SDNA":
        flags = ["/ENTRY:main", "/EXPORT:NvOptimusEnablement", "/EXPORT:AmdPowerXpressRequestHighPerformance"]
    else:
        objects = [work / "main.obj", *objects, work / "bitmap.obj"]
        libraries.extend(["dsound", "ws2_32", "libucrt", "ucrt"])
        flags = ["/ENTRY:entrypoint", "/RANGE:opengl32", "/UNSAFEIMPORT", "/UNALIGNCODE",
                 "/HASHSIZE:1000", "/EXPORT:NvOptimusEnablement=1"]
    paths = [VC / "lib/x86", *(SDK / "Lib" / VERSION / x / "x86" for x in ("um", "ucrt"))]
    sizes = []
    hashes = []
    mode, tries, orders = PROFILES[profile]
    for i in range(REPEATS):
        output = work / f"{project}-{label}-{i}.exe"
        run(work, linker, "/SUBSYSTEM:WINDOWS", *flags, f"/COMPMODE:{mode}", f"/HASHTRIES:{tries}",
            f"/ORDERTRIES:{orders}", *("/LIBPATH:" + str(p) for p in paths), *objects,
            *(x + ".lib" for x in libraries), "/OUT:" + str(output))
        data = output.read_bytes()
        offset = int.from_bytes(data[60:64], "little")
        if data[:2] != b"MZ" or data[offset:offset+6] != b"PE\0\0L\x01":
            raise ValueError(f"Invalid Win32 output: {output}")
        sizes.append(len(data))
        hashes.append(hashlib.sha256(data).hexdigest())
    return sum(p.stat().st_size for p in objects), sizes, hashes


def variants(root, group, modules, goal):
    if goal == "original":
        yield [root / m / "original/module.obj" for m in modules], 0, "reference", "original"
        return
    ranked = [[r for r in group if r[0] == m and r[1] == goal] for m in modules]
    if any(not choices or choices[0][2] != "original" for choices in ranked):
        raise ValueError(f"Missing reference for {goal}")
    base = [choices[0] for choices in ranked]
    # Change one module at a time. Never assume independently verified changes compose.
    trials = [base]
    for i, choices in enumerate(ranked):
        for choice in choices[1:]:
            trials.append(base[:i] + [choice] + base[i+1:])
    for trial in trials:
        yield ([root / r[3] for r in trial], sum(int(r[5]) for r in trial),
               " | ".join(r[4] for r in trial), " | ".join(r[2] for r in trial))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--profile", choices=PROFILES, default="instant")
    parser.add_argument("--rules", action="store_true", help="Include individual phase 46 rules and their combination")
    args = parser.parse_args()
    profile = args.profile
    goals = ["original", "SIZE", "COMPRESSED_SIZE"]
    if args.rules:
        goals.extend(["LIFETIME", "SCHEDULE", "CODE", "DATA", "SECTIONS", "COMBINED"])
    linker = tool(Path(os.environ["AGM_CRINKLER"]),
                  "86e4d861105de24a9f599a5e7319e45d052c0dc2413bbe7a08fbd71ab5fb49d8")
    root = BUILD / (BUILD / "project-objects.txt").read_text().strip()
    if root.parent != BUILD or not root.name.startswith("project-objects-"):
        raise ValueError("Run AsmCorpusTest.projectObjects first")
    work = Path(tempfile.mkdtemp(dir=root, prefix="links-"))
    print(work, flush=True)
    compile_flux(work, Path(os.environ["AGM_CORPUS"]).resolve())
    with (root / "objects.tsv").open(encoding="utf-8") as stream:
        rows = list(csv.reader(stream, delimiter="\t"))
    results = ["profile\tproject\tgoal\tobjectFiles\texeBytes\tsaved\tverification\tsha256\tpaths"]
    trials = ["project\tlabel\tobjectFiles\texeBytes\tsha256\tpaths\tverification"]
    for project in ("SDNA", "fluxerator"):
        group = [r for r in rows if r[0].startswith(project + "/")]
        modules = list(dict.fromkeys(r[0] for r in group))
        if len(modules) != 2:
            raise ValueError(project)
        for goal in goals:
            best = None
            for i, (inputs, payload, status, paths) in enumerate(variants(root, group, modules, goal)):
                label = goal if i == 0 else f"{goal}-{i}"
                total, sizes, hashes = link(work, project, linker, inputs, label, profile)
                trials.append(f"{project}\t{label}\t{total}\t{sizes}\t{','.join(hashes)}\t{paths}\t{status}")
                if best is None or (payload < best[0] if goal == "SIZE" else max(sizes) < min(best[2])):
                    best = payload, total, sizes, hashes, status, paths
            if goal == "original":
                reference = best
                baseline = min(reference[2])
            elif goal != "SIZE" and max(best[2]) >= baseline:
                best = (*reference[:4], best[4], "original")
            _, total, sizes, hashes, status, paths = best
            row = f"{profile}\t{project}\t{goal}\t{total}\t{sizes}\t{baseline - max(sizes)}\t{status}"
            print(row, flush=True)
            results.append(row + "\t" + ",".join(hashes) + "\t" + paths)
    (work / "trials.tsv").write_text("\n".join(trials) + "\n", encoding="utf-8")
    (work / "results.tsv").write_text("\n".join(results) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
