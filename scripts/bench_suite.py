#!/usr/bin/env python3
"""Correctness-checked native CPU-time runner for local SPL workloads."""
import argparse
import hashlib
import json
import os
import resource
import statistics
import subprocess
import tempfile
import time
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def run(argv, *, stdin=None, timeout=60):
    result = subprocess.run(
        [str(part) for part in argv], input=stdin, stdout=subprocess.PIPE,
        stderr=subprocess.PIPE, timeout=timeout, cwd=ROOT,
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
    if any(not name for name in names) or len(names) != len(set(names)):
        raise ValueError("benchmark names must be present and unique")
    for case in cases:
        for key in ("source", "stdin", "stdout"):
            fixture = (ROOT / case[key]).resolve()
            if ROOT not in fixture.parents or not fixture.is_file():
                raise ValueError(f"missing or out-of-repository fixture: {case[key]}")
            case[key] = fixture
    return cases


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--manifest", type=Path, default=ROOT / "benchmarks/manifest.json")
    parser.add_argument("--antlr-jar", type=Path, default=Path(os.environ.get(
        "ANTLR_JAR", "/usr/local/share/antlr/antlr.jar")))
    parser.add_argument("--rounds", type=int, default=10)
    parser.add_argument("--warmups", type=int, default=2)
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
    java = os.environ.get("JAVA", "java")
    opt = os.environ.get("P6_OPT", "opt-19")
    clang = os.environ.get("P6_CLANG", "clang-19")
    run(["make", "build", f"ANTLR_JAR={antlr}"], timeout=max(args.timeout, 120))
    reports = []

    with tempfile.TemporaryDirectory(prefix="cs323-bench-", dir=temp_root) as directory:
        work = Path(directory)
        for case in cases:
            ll = work / f"{case['name']}.ll"
            exe = work / case["name"]
            ir = run([java, "-Xmx128m", "-cp", f"{ROOT / 'target/project.jar'}{os.pathsep}{antlr}",
                      "Main", "--emit-ir", case["source"]], timeout=args.timeout)
            ll.write_bytes(ir)
            run([opt, "-passes=verify", "-disable-output", ll], timeout=args.timeout)
            run([clang, "-O0", ll, ROOT / "runtime/runtime.c", "-o", exe], timeout=args.timeout)

            stdin = case["stdin"].read_bytes()
            expected = case["stdout"].read_bytes()
            cpu_samples = []
            wall_samples = []
            for index in range(args.warmups + args.rounds):
                cpu_before = child_cpu_seconds()
                wall_before = time.perf_counter()
                actual = run([exe], stdin=stdin, timeout=args.timeout)
                cpu = child_cpu_seconds() - cpu_before
                wall = time.perf_counter() - wall_before
                if actual != expected:
                    raise RuntimeError(
                        f"{case['name']} output mismatch: expected {expected!r}, got {actual!r}")
                if index >= args.warmups:
                    cpu_samples.append(cpu)
                    wall_samples.append(wall)

            report = {
                "name": case["name"],
                "cpu_seconds_mean": statistics.mean(cpu_samples),
                "cpu_seconds_median": statistics.median(cpu_samples),
                "wall_seconds_median": statistics.median(wall_samples),
                "rounds": args.rounds,
                "warmups": args.warmups,
            }
            reports.append(report)
            print(f"[PASS] {case['name']}: CPU mean {report['cpu_seconds_mean'] * 1000:.3f} ms; "
                  f"median {report['cpu_seconds_median'] * 1000:.3f} ms")

    document = {
        "measured_at_utc": datetime.now(timezone.utc).isoformat(),
        "compiler_commit": run(["git", "rev-parse", "HEAD"]).decode().strip(),
        "working_diff_sha256": hashlib.sha256(
            run(["git", "diff", "HEAD", "--binary"])).hexdigest(),
        "working_tree_status": run(["git", "status", "--short"]).decode().splitlines(),
        "antlr_jar": str(antlr),
        "rounds": args.rounds,
        "warmups": args.warmups,
        "benchmarks": reports,
        "note": "Local results only; not comparable to the course OJ leaderboard.",
    }
    encoded = json.dumps(document, indent=2) + "\n"
    if args.output:
        output = args.output.resolve() if args.output.is_absolute() else (ROOT / args.output).resolve()
        if ROOT not in output.parents:
            parser.error("report output must be inside the repository")
        output.parent.mkdir(parents=True, exist_ok=True)
        output.write_text(encoded, encoding="utf-8")
        print(f"[REPORT] {output.relative_to(ROOT)}")
    print("Local measurements only; run baseline and candidate on the same machine/toolchain.")


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, ValueError, OSError, subprocess.TimeoutExpired) as error:
        raise SystemExit(f"[FAIL] {error}")
