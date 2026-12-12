#!/usr/bin/env python3
"""Correctness-checked native CPU-time runner for local SPL workloads."""
import argparse
import csv
import hashlib
import io
import json
import os
import platform
import resource
import statistics
import subprocess
import tempfile
import time
import zipfile
from datetime import datetime, timezone
from pathlib import Path

from bench_cases import extra_cases

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_MANIFEST = ROOT / "benchmarks/manifest.json"
TARGET_BASELINE = "b7f244814b95177edd24c4b4b16acd3da38770d8"
TARGET_SPEEDUP = 2.3
STRETCH_SPEEDUP = 3.5


def run(argv, *, stdin=None, timeout=60, cwd=ROOT):
    result = subprocess.run(
        [str(part) for part in argv], input=stdin, stdout=subprocess.PIPE,
        stderr=subprocess.PIPE, timeout=timeout, cwd=cwd,
    )
    if result.returncode:
        detail = result.stderr.decode(errors="replace")[:2000]
        raise RuntimeError(f"command failed ({result.returncode}): {argv[0]}\n{detail}")
    return result.stdout


def child_cpu_seconds():
    usage = resource.getrusage(resource.RUSAGE_CHILDREN)
    return usage.ru_utime + usage.ru_stime


def load_manifest(path):
    document = json.loads(path.read_text(encoding="utf-8"))
    cases = document.get("benchmarks")
    if not isinstance(cases, list) or not cases:
        raise ValueError("manifest must contain a non-empty benchmarks list")
    if any(not isinstance(case, dict) for case in cases):
        raise ValueError("each benchmark must be a JSON object")
    names = [case.get("name") for case in cases]
    if (any(not isinstance(name, str) or not name.replace("_", "").isalnum() for name in names)
            or len(names) != len(set(names))):
        raise ValueError("benchmark names must be present and unique")
    for case in cases:
        for key in ("source", "stdin", "stdout"):
            if not isinstance(case.get(key), str):
                raise ValueError(f"{case['name']}: missing or invalid {key}")
            fixture = (ROOT / case[key]).resolve()
            if ROOT not in fixture.parents or not fixture.is_file():
                raise ValueError(f"missing or out-of-repository fixture: {case[key]}")
            case[key] = fixture
    return cases


def build_baseline(ref, work, antlr, timeout):
    # Build only compiler sources from the selected revision, in an isolated directory.
    tree = work / "baseline"
    archive = run(["git", "archive", "--format=zip", ref, "Splc.g4", "src/main/java/impl"])
    with zipfile.ZipFile(io.BytesIO(archive)) as files:
        files.extractall(tree)
    for path in ("Makefile", "SplLexer.g4", "src/main/java/Main.java", "runtime/runtime.c"):
        dest = tree / path
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_bytes((ROOT / path).read_bytes())
    run(["make", "build", f"ANTLR_JAR={antlr}"], timeout=max(timeout, 120), cwd=tree)
    return tree / "target/project.jar"


def compile_native(jar, source, dest, antlr, timeout):
    ll = dest.with_suffix(".ll")
    cp = f"{jar}{os.pathsep}{antlr}"
    ll.write_bytes(run([os.getenv("JAVA", "java"), "-Xmx128m", "-cp", cp,
                        "Main", "--emit-ir", source], timeout=timeout))
    run([os.getenv("P6_OPT", "opt-19"), "-passes=verify", "-disable-output", ll], timeout=timeout)
    run([os.getenv("P6_CLANG", "clang-19"), "-O0", ll, ROOT / "runtime/runtime.c",
         "-o", dest], timeout=timeout)


def compile_c(source, dest, level, timeout):
    # Extended performance programs use only the common SPL/C subset.
    # Compile the same computation as a separate C translation unit.
    c_file = dest.with_suffix(".c")
    c_file.write_bytes(b"int read(void);\nint write(int);\n" + source.read_bytes())
    run([os.getenv("P6_CLANG", "clang-19"), f"-O{level}", c_file,
         ROOT / "runtime/runtime.c", "-o", dest], timeout=timeout)


def checked_run(exe, stdin, expected, timeout, context):
    try:
        actual = run([exe], stdin=stdin, timeout=timeout)
    except (RuntimeError, subprocess.TimeoutExpired) as exc:
        raise RuntimeError(f"{context} stdin={stdin[:160]!r}: {exc}") from exc
    if actual != expected:
        raise RuntimeError(f"{context} stdin={stdin[:160]!r}: expected {expected[:200]!r}, "
                           f"got {actual[:200]!r}")


def prepare(case, jars, work, args, antlr, check):
    name = case["name"]
    exes = {}
    for key, jar in jars.items():
        dest = work / f"{name}-{key}"
        check["stage"] = f"compile {key}"
        compile_native(jar, case["source"], dest, antlr, args.timeout)
        exes[key] = dest
    if case["group"] == "extended" and not args.check_only:
        for level in args.c_levels:
            key = f"clang_O{level}"
            check["stage"] = f"compile {key}"
            dest = work / f"{name}-{key}"
            compile_c(case["source"], dest, level, args.timeout)
            exes[key] = dest
    for number, (stdin, expected) in enumerate(case["vectors"], 1):
        check["input_number"] = number
        for key, exe in exes.items():
            check["stage"] = f"{key} input {number}"
            checked_run(exe, stdin, expected, args.timeout, f"{name}/{key} input {number}")
        check["passed"] = number
    check.update(stage="passed", variants=list(exes))
    del check["input_number"]
    print(f"[CHECK] {name} {check['passed']}/{check['total']} ({', '.join(exes)})", flush=True)
    return exes


def summary(samples):
    times = [row["cpu"] for row in samples]
    mean = statistics.mean(times)
    if mean <= 0:
        raise RuntimeError("CPU timing resolution insufficient")
    return {"cpu_seconds_mean": mean, "cpu_seconds_median": statistics.median(times),
            "cpu_cv_percent": 100 * statistics.stdev(times) / mean if len(times) > 1 else None,
            "wall_seconds_median": statistics.median(row["wall"] for row in samples)}


def measure(case, exes, args):
    name = case["name"]
    stdin, expected = case["vectors"][-1]
    samples = {key: [] for key in exes}
    keys = list(exes)
    for i in range(-args.warmups, args.rounds):
        # Rotate the first executable. With two builds this alternates A/B and B/A.
        pos = i % len(keys)
        for key in keys[pos:] + keys[:pos]:
            phase = f"warmup {i + args.warmups + 1}" if i < 0 else f"round {i + 1}"
            before = child_cpu_seconds()
            start = time.perf_counter()
            checked_run(exes[key], stdin, expected, args.timeout, f"{name}/{key} {phase}")
            wall = time.perf_counter() - start
            cpu = child_cpu_seconds() - before
            if i >= 0:
                samples[key].append({"cpu": cpu, "wall": wall})

    stats = {key: summary(rows) for key, rows in samples.items()}
    result = {"name": name, "group": case["group"], **stats["candidate"],
              "samples_seconds": samples, "variants": stats, "baseline": stats["baseline"],
              "rounds": args.rounds, "warmups": args.warmups,
              "fixture_sha256": {"source": hashlib.sha256(case["source"].read_bytes()).hexdigest(),
                                 "stdin": hashlib.sha256(stdin).hexdigest(),
                                 "stdout": hashlib.sha256(expected).hexdigest()}}
    mean = result["cpu_seconds_mean"]
    ref = result["baseline"]["cpu_seconds_mean"]
    result["speedup"] = ref / mean
    result["time_change_percent"] = (mean / ref - 1) * 100
    ratios = {k: s["cpu_seconds_mean"] / mean for k, s in stats.items() if k != "candidate"}
    result["speedups_vs"] = ratios
    warnings = []
    for key, values in stats.items():
        if values["cpu_seconds_mean"] < 0.005:
            warnings.append(f"{key} <5ms")
        if (values["cpu_cv_percent"] or 0) > 5:
            warnings.append(f"{key} CV>5%")
    result["warnings"] = warnings
    comparisons = " ".join(f"vs {k} {v:.4f}x" for k, v in ratios.items() if k != "baseline")
    print(f"[PASS] {name}: CPU mean {ref*1000:.3f} -> {mean*1000:.3f} ms, "
          f"candidate median {result['cpu_seconds_median']*1000:.3f} ms, "
          f"{ref/mean:.4f}x {comparisons}", flush=True)
    if warnings:
        print("[NOISE] " + ", ".join(warnings))
    return result


def summarize(document, manifest, groups, args):
    for group in ("core", "extended"):
        rows = [r for r in document["benchmarks"] if r["group"] == group]
        if not rows:
            continue
        means = {key: statistics.geometric_mean(r["speedups_vs"][key] for r in rows)
                 for key in rows[0]["speedups_vs"]}
        document["group_speedups"][group] = means
        print(f"[SUMMARY] {group} ({len(rows)}) " +
              ", ".join(f"vs {k} {v:.4f}x" for k, v in means.items()))
        if group == "core":
            document["geometric_mean_speedup"] = means["baseline"]
            if args.case:
                document["local_goal"] = {"status": "comparison_only"}
            else:
                record_target(document, manifest, groups["core"])


def record_target(document, manifest, cases):
    # A different compiler baseline or workload mix changes the meaning of the ratio.
    goal = {"target": TARGET_SPEEDUP, "stretch": STRETCH_SPEEDUP, "status": "comparison_only"}
    document["local_goal"] = goal
    if document["baseline_commit"] != TARGET_BASELINE or manifest != DEFAULT_MANIFEST:
        print("[GOAL] Comparison only (different baseline or manifest)")
        return
    fixtures = [case[k] for case in cases for k in ("source", "stdin", "stdout")]
    if run(["git", "diff", "--name-only", TARGET_BASELINE, "--", manifest, *fixtures]):
        print("[GOAL] Comparison only (workloads changed since baseline)")
        return
    speed = document["geometric_mean_speedup"]
    if speed >= STRETCH_SPEEDUP:
        goal["status"] = "stretch_met"
    elif speed >= TARGET_SPEEDUP:
        goal["status"] = "target_met"
    else:
        goal["status"] = "below_target"
    print(f"[GOAL] {goal['status']} | target {TARGET_SPEEDUP:.1f}x | stretch {STRETCH_SPEEDUP:.1f}x")


def select_cases(args, manifest):
    groups = {}
    if args.suite in ("core", "all"):
        core = load_manifest(manifest)
        for case in core:
            case.update(group="core", vectors=[(case["stdin"].read_bytes(), case["stdout"].read_bytes())])
        groups["core"] = core
    for group in ("checks", "extended"):
        if args.suite in (group, "all"):
            groups[group] = list(extra_cases(group, args.case))
    cases = [c for group in groups.values() for c in group if not args.case or c["name"] == args.case]
    if not cases or len({c["name"] for c in cases}) != len(cases):
        raise ValueError("No matching case or duplicate names. Check --suite and --case.")
    return groups, cases


def run_suite(document, cases, groups, manifest, args, work, antlr):
    jars = {}
    if not args.check_only:
        jars["baseline"] = build_baseline(document["baseline_commit"], work, antlr, args.timeout)
    jars["candidate"] = ROOT / "target/project.jar"
    timed = []
    # All correctness checks must succeed before any speedup can be reported.
    for case in cases:
        name = case["name"]
        document["current_case"] = name
        check = {"name": name, "group": case["group"], "passed": 0, "total": len(case["vectors"]),
                 "source_sha256": hashlib.sha256(case["source"].read_bytes()).hexdigest()}
        document["checks"].append(check)
        variants = {"candidate": jars["candidate"]} if case["group"] == "checks" else jars
        exes = prepare(case, variants, work, args, antlr, check)
        if case["group"] != "checks" and not args.check_only:
            timed.append((case, exes))
    count = sum(row["passed"] for row in document["checks"])
    print(f"[CORRECT] {count}/{document['input_count']} inputs, {len(cases)} programs", flush=True)
    if timed:
        allowed = os.sched_getaffinity(0)
        try:
            cpu = min(allowed) if args.cpu is None else args.cpu
            if cpu not in allowed:
                raise ValueError(f"CPU {cpu} unavailable, choose from {sorted(allowed)}")
            document["cpu"] = cpu
            os.sched_setaffinity(0, {cpu})
            for case, exes in timed:
                document["current_case"] = case["name"]
                document["benchmarks"].append(measure(case, exes, args))
        finally:
            os.sched_setaffinity(0, allowed)
        summarize(document, manifest, groups, args)
    del document["current_case"]
    document["status"] = "passed"


def save_failure(document, cases, work, dest):
    """Keep the failing input and IR before the temporary build directory goes away."""
    name = document.get("current_case")
    if not name:
        return
    case = next(c for c in cases if c["name"] == name)
    check = next(c for c in document["checks"] if c["name"] == name)
    number = check.get("input_number", len(case["vectors"]))
    stdin, expected = case["vectors"][number - 1]
    dest.mkdir(parents=True, exist_ok=True)
    (dest / "input.txt").write_bytes(stdin)
    (dest / "expected.txt").write_bytes(expected)
    (dest / "source.spl").write_bytes(case["source"].read_bytes())
    for ll in work.glob(f"{name}-*.ll"):
        (dest / ll.name).write_bytes(ll.read_bytes())
    document["diagnostics"] = str(dest.relative_to(ROOT))
    print(f"[DIAGNOSTICS] {document['diagnostics']}")


def save_csv(path, document):
    with path.open("w", encoding="utf-8", newline="") as stream:
        writer = csv.writer(stream)
        writer.writerow(["group", "name", "variant", "mean_ms", "median_ms", "cpu_cv_percent",
                         "speedup_over_variant", "candidate_commit", "baseline_commit"])
        for row in document["benchmarks"]:
            for key, stat in row["variants"].items():
                writer.writerow([row["group"], row["name"], key, stat["cpu_seconds_mean"] * 1000,
                                 stat["cpu_seconds_median"] * 1000, stat["cpu_cv_percent"],
                                 row["speedups_vs"].get(key, 1.0),
                                 document["compiler_commit"], document["baseline_commit"]])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--suite", choices=("core", "checks", "extended", "all"), default="core",
                        help="original four, semantics, longer kernels, or all programs")
    parser.add_argument("--case", help="select a single program in the suite by name")
    parser.add_argument("--check-only", action="store_true", help="check candidate outputs without timing")
    parser.add_argument("--cpu", type=int, help="pin timed runs to this allowed logical CPU")
    parser.add_argument("--c-levels", type=int, nargs="+", choices=(0, 1, 2), default=[0],
                        help="Clang levels for independent C references in the extended suite")
    parser.add_argument("--manifest", type=Path, default=DEFAULT_MANIFEST)
    parser.add_argument("--antlr-jar", type=Path, default=Path(os.environ.get(
        "ANTLR_JAR", "/usr/local/share/antlr/antlr.jar")))
    parser.add_argument("--rounds", type=int, default=10)
    parser.add_argument("--warmups", type=int, default=2)
    parser.add_argument("--baseline", default=TARGET_BASELINE, help="Git revision for paired CPU timing")
    parser.add_argument("--output", type=Path, help="write the report as JSON")
    parser.add_argument("--timeout", type=int, default=60)
    args = parser.parse_args()
    if args.rounds < 1 or args.warmups < 0 or args.timeout < 1:
        parser.error("rounds and timeout must be positive; warmups cannot be negative")

    args.c_levels = list(dict.fromkeys(args.c_levels))
    manifest = args.manifest.resolve()
    if ROOT not in manifest.parents or not manifest.is_file():
        parser.error("manifest must be an existing file inside the repository")
    antlr = args.antlr_jar.expanduser().resolve()
    if not antlr.is_file():
        parser.error(f"ANTLR complete JAR not found: {antlr}")
    groups, cases = select_cases(args, manifest)
    if all(case["group"] == "checks" for case in cases):
        args.check_only = True
    temp_root = Path.home() / "tmp/project6-bench"
    temp_root.mkdir(parents=True, exist_ok=True)
    now = datetime.now(timezone.utc)
    directory = ROOT / "reports/bench"
    directory.mkdir(parents=True, exist_ok=True)
    report = directory / (now.strftime("%Y%m%dT%H%M%S.%fZ") + ".json")
    output = (ROOT / args.output).resolve() if args.output else None
    if output and (ROOT not in output.parents or output.suffix != ".json"):
        parser.error("extra report must be a JSON file inside the repository")
    document = {"measured_at_utc": now.isoformat(), "status": "incomplete",
                "input_count": sum(len(c["vectors"]) for c in cases),
                "reference_sha256": hashlib.sha256((ROOT / "scripts/bench_cases.py").read_bytes()).hexdigest(),
                "suite": args.suite, "case": args.case, "check_only": args.check_only,
                "checks": [], "group_speedups": {}, "c_levels": args.c_levels,
                "machine": platform.uname()._asdict(), "antlr_jar": str(antlr),
                "rounds": args.rounds, "warmups": args.warmups, "benchmarks": [],
                "note": "Local paired CPU means, not official OJ speedups."}
    try:
        head = run(["git", "rev-parse", "HEAD"]).decode().strip()
        document["compiler_commit"] = head
        paths = ["Splc.g4", "src/main/java/impl"]
        status = run(["git", "status", "--short", "--", *paths]).decode().splitlines()
        document["compiler_changes"] = status
        document["compiler_sha256"] = {
            str(p.relative_to(ROOT)): hashlib.sha256(p.read_bytes()).hexdigest()
            for p in [ROOT / "Splc.g4", *sorted((ROOT / "src/main/java/impl").rglob("*.java"))]}
        print(f"[CANDIDATE] {head[:12]}" + (" (modified)" if status else ""), flush=True)
        if not args.check_only:
            ref = run(["git", "rev-parse", "--verify", "--end-of-options",
                       args.baseline + "^{commit}"]).decode().strip()
            document["baseline_commit"] = ref
            print(f"[BASELINE] {ref[:12]}", flush=True)
        document["clang"] = run([os.getenv("P6_CLANG", "clang-19"), "--version"]).decode().splitlines()[0]
        run(["make", "build", f"ANTLR_JAR={antlr}"], timeout=max(args.timeout, 120))
        with tempfile.TemporaryDirectory(prefix="cs323-bench-", dir=temp_root) as tmp:
            try:
                run_suite(document, cases, groups, manifest, args, Path(tmp), antlr)
            except Exception:
                try:
                    save_failure(document, cases, Path(tmp), report.with_suffix(".failure"))
                except OSError as error:
                    document["diagnostic_error"] = str(error)
                raise
    except Exception as exc:
        document.update(status="failed", error=str(exc))
        if "current_case" in document:
            print(f"[CASE] {document['current_case']}")
        raise
    finally:
        document["passed_inputs"] = sum(c["passed"] for c in document["checks"])
        encoded = json.dumps(document, indent=2) + "\n"
        report.write_text(encoded, encoding="utf-8")
        print(f"[REPORT] {report.relative_to(ROOT)}")
        if document["benchmarks"]:
            save_csv(report.with_suffix(".csv"), document)
            print(f"[CSV] {report.with_suffix('.csv').relative_to(ROOT)}")
        if output:
            output.parent.mkdir(parents=True, exist_ok=True)
            output.write_text(encoded, encoding="utf-8")


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, ValueError, OSError, subprocess.TimeoutExpired) as error:
        raise SystemExit(f"[FAIL] {error}")
