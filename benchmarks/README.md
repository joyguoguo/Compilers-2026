# Local SPL benchmark suite

This suite is for comparing compiler revisions on this machine. It is not the
course's hidden benchmark and its scores are not comparable to OJ results.

The workload shapes are informed by established suites: loop and array kernels
from PolyBench/C, plus repeatable warm-up and timing practices used by Embench.
The programs here are original SPL fixtures and do not copy benchmark source.

## Run

From the repository root on the course Debian environment:

```sh
python3 scripts/bench_suite.py \
  --antlr-jar "$HOME/tools/antlr/antlr-4.13.2-complete.jar" \
  --rounds 10 --warmups 2
```

Run the Python entry point directly so the course Makefile stays unmodified.
The runner builds the working compiler and the compiler at `b7f2448` (the first
OJ package revision) in separate directories with the same framework. Override
the reference with `--baseline a29e2fc` or another locally available Git commit.
Each IR module goes through `opt-19 -passes=verify` and `clang-19 -O0`. Both
executables run on one allowed CPU, alternating their order each round.
Every execution, including warm-ups, must match the same expected stdout.
Only native runs contribute to the CPU mean and median. Each speedup is the
baseline CPU mean divided by the candidate mean.

The local target is **2.3×** and the stretch goal is **3.5×** for the geometric
mean of the original four speedups against `b7f2448`. After all four pass,
`[GOAL]` and the JSON field `local_goal.status` report `below_target`,
`target_met`, or `stretch_met`. Other baselines, custom manifests and modified
fixtures receive `comparison_only`. Missing a speed target does not fail a
correct run.

Each run automatically saves a timestamped JSON file under `reports/bench/`
on the machine running the script. It includes both revisions, uncommitted
compiler changes, source and fixture hashes, machine, Clang, timing samples
and speedups. Failures during build or measurement also save a partial report.
`--output reports/latest.json` optionally writes a second copy.
See [HISTORY.md](HISTORY.md) for recorded local and OJ summaries.
Correct output is required for every timed run. Do not tune behavior to these
fixtures; optimizations must preserve the official SPL semantics for arbitrary
valid programs.

## Adding a workload

Add `.spl`, `.stdin`, and `.stdout` fixtures under `benchmarks/`, then add their
relative paths and a stable name to `manifest.json`. Choose inputs large enough
to measure, but bounded enough for a local iteration. Check expected output
independently before trusting timing results.
