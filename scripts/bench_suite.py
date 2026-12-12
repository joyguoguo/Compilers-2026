#!/usr/bin/env python3
"""Correctness-checked native CPU-time runner for local SPL workloads."""
import argparse
import hashlib
import io
import json
import platform
import zipfile
import os
import resource
import statistics
import subprocess
import tempfile
import time
from datetime import datetime, timezone
from pathlib import Path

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
    names = [case.get("name") for case in cases]
    if any(not isinstance(name, str) or not name.replace("_", "").isalnum() for name in names) or len(names) != len(set(names)):
        raise ValueError("benchmark names must be present and unique")
    for case in cases:
        for key in ("source", "stdin", "stdout"):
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


def measure(case, jars, work, args, antlr):
    name = case["name"]
    stdin, expected = case["stdin"].read_bytes(), case["stdout"].read_bytes()
    exes = {key: work / f"{name}-{key}" for key in jars}
    for key, jar in jars.items():
        compile_native(jar, case["source"], exes[key], antlr, args.timeout)
    samples = {key: [] for key in jars}
    for i in range(-args.warmups, args.rounds):
        order = list(jars)
        if i % 2:
            order.reverse()
        for key in order:
            before = child_cpu_seconds()
            start = time.perf_counter()
            actual = run([exes[key]], stdin=stdin, timeout=args.timeout)
            wall = time.perf_counter() - start
            cpu = child_cpu_seconds() - before
            if actual != expected:
                raise RuntimeError(f"{name}/{key}: expected {expected[:200]!r}, got {actual[:200]!r}")
            if i >= 0:
                samples[key].append({"cpu": cpu, "wall": wall})

    def summary(key):
        times = [row["cpu"] for row in samples[key]]
        return {"cpu_seconds_mean": statistics.mean(times),
                "cpu_seconds_median": statistics.median(times),
                "wall_seconds_median": statistics.median(row["wall"] for row in samples[key])}

    result = {"name": name, **summary("candidate"), "samples_seconds": samples,
              "rounds": args.rounds, "warmups": args.warmups,
              "fixture_sha256": {k: hashlib.sha256(case[k].read_bytes()).hexdigest()
                                 for k in ("source", "stdin", "stdout")}}
    mean = result["cpu_seconds_mean"]
    median = result["cpu_seconds_median"]
    result["baseline"] = summary("baseline")
    ref = result["baseline"]["cpu_seconds_mean"]
    if min(mean, ref) <= 0:
        raise RuntimeError(f"{name}: CPU timing resolution insufficient")
    result["speedup"] = ref / mean
    result["time_change_percent"] = (mean / ref - 1) * 100
    print(f"[PASS] {name}: CPU mean {ref*1000:.3f} -> {mean*1000:.3f} ms, "
          f"candidate median {median*1000:.3f} ms, {ref/mean:.4f}x", flush=True)
    return result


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


def main():
    parser = argparse.ArgumentParser(description=__doc__)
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

    manifest = args.manifest.resolve()
    if ROOT not in manifest.parents or not manifest.is_file():
        parser.error("manifest must be an existing file inside the repository")
    antlr = args.antlr_jar.expanduser().resolve()
    if not antlr.is_file():
        parser.error(f"ANTLR complete JAR not found: {antlr}")
    cases = load_manifest(manifest)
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
        ref = run(["git", "rev-parse", "--verify", "--end-of-options",
                   args.baseline + "^{commit}"]).decode().strip()
        document["baseline_commit"] = ref
        print(f"[BASELINE] {ref[:12]}", flush=True)
        document["clang"] = run([os.getenv("P6_CLANG", "clang-19"), "--version"]).decode().splitlines()[0]
        run(["make", "build", f"ANTLR_JAR={antlr}"], timeout=max(args.timeout, 120))
        with tempfile.TemporaryDirectory(prefix="cs323-bench-", dir=temp_root) as tmp:
            work = Path(tmp)
            jars = {"baseline": build_baseline(ref, work, antlr, args.timeout),
                    "candidate": ROOT / "target/project.jar"}
            allowed = os.sched_getaffinity(0)
            try:
                document["cpu"] = min(allowed)
                os.sched_setaffinity(0, {min(allowed)})
                for case in cases:
                    document["current_case"] = case["name"]
                    document["benchmarks"].append(measure(case, jars, work, args, antlr))
            finally:
                os.sched_setaffinity(0, allowed)
        del document["current_case"]
        speed = statistics.geometric_mean(row["speedup"] for row in document["benchmarks"])
        document.update(status="passed", geometric_mean_speedup=speed)
        print(f"[SUMMARY] Geometric mean {speed:.4f}x (local only)")
        record_target(document, manifest, cases)
    except Exception as exc:
        document.update(status="failed", error=str(exc))
        raise
    finally:
        encoded = json.dumps(document, indent=2) + "\n"
        report.write_text(encoded, encoding="utf-8")
        print(f"[REPORT] {report.relative_to(ROOT)}")
        if output:
            output.parent.mkdir(parents=True, exist_ok=True)
            output.write_text(encoded, encoding="utf-8")


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, ValueError, OSError, subprocess.TimeoutExpired) as error:
        raise SystemExit(f"[FAIL] {error}")
