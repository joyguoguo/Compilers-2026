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

The runner builds the compiler once, emits one IR module per workload, verifies
each module with `opt-19`, compiles it with `clang-19 -O0`, checks stdout against
the fixture, and reports CPU-time mean and median. Compilation and verifier time
are excluded from workload timings. Results are machine-local; compare revisions
on the same otherwise-idle machine with the same toolchain and arguments.

To compare revisions, record a JSON report before and after a change. Keep the
compiler commit, tool versions, machine, and runner arguments with the reports.
Correct output is required for every timed run. Do not tune behavior to these
fixtures; optimizations must preserve the official SPL semantics for arbitrary
valid programs.

## Adding a workload

Add `.spl`, `.stdin`, and `.stdout` fixtures under `benchmarks/`, then add their
relative paths and a stable name to `manifest.json`. Choose inputs large enough
to measure, but bounded enough for a local iteration. Check expected output
independently before trusting timing results.
