# Project 6 性能记录

## Debian 本地基准

每项预热 2 次、计时 10 次。加速比 = 参考 CPU 均值 ÷ 当轮 CPU 均值，时间变化 = 当轮均值 ÷ 参考均值 − 1。

### 当前目标（R04 起）

以 `b7f2448` 为基线，原有四项用例全部正确后，取四个加速比的几何平均。**2.3× 达标，3.5× 为冲刺目标**。历史各轮保留当时的目标和实测数据。

R04 完整套件复测的核心组为 **1.8361×**。若基线耗时保持不变，四项候选 CPU 时间的几何平均还需下降约 20.2% 才能达到 2.3×，下降约 47.5% 才能达到 3.5×。

### R01–R02 独立计时

每格依次记录 CPU 均值 / 中位数（ms）。参考为第一次完整通过的 R01。

| 用例 | R01 | R02 | R02 相对 R01 | 时间变化 | 达到 1.5× 所需均值上限（约 ms） |
|---|---:|---:|---:|---:|---:|
| loop_increment | 10.615 / 10.535 | 10.296 / 10.248 | 1.0310× | −3.01% | 7.077 |
| array_fill_scan | 2.463 / 2.412 | 2.735 / 2.506 | 0.9005× | +11.04% | 1.642 |
| loop_branch | 22.129 / 22.105 | 22.006 / 21.915 | 1.0056× | −0.56% | 14.753 |
| public_sample | 10.357 / 10.357 | 10.524 / 10.421 | 0.9841× | +1.61% | 6.905 |

- R01 为修正数组期望值后的首次完整记录，4/4 通过。已包含常量折叠。未记录 Debian HEAD 和逐次原始计时。
- R02 于 2026-12-13 收到，4/4 通过。四项加速比的几何平均为 0.9791×。当时待测提交为 `a29e2fc`（基本块内标量复用），日志未显示 Debian HEAD，无法确认实际版本。两轮独立计时，未交替执行。
- R02 单独运行的 `make test` 通过，CPU 中位数 10.053 ms，墙钟中位数 10.612 ms。该命令的计时轮数与上表不同。
- 数组用例只有 4096 项，单次进程启动开销可能影响结果。以上单次差异不足以证明某项优化有效或退化。

### R03 · 2026-12-13 00:34（北京时间）

基线 `b7f244814b95`，候选 `4dbdb6c08402`。本轮改为在同一 CPU 核心交替运行两个版本，下表使用此次重测的基线。候选包含局部整数 SSA、循环展开、分支简化和常量除法优化。

| 用例 | 基线均值 (ms) | 候选均值 (ms) | 候选中位数 (ms) | 加速比 | 达到 1.5× 所需均值上限（约 ms） |
|---|---:|---:|---:|---:|---:|
| loop_increment | 12.785 | 7.839 | 7.791 | 1.6310× | 8.523 |
| array_fill_scan | 3.016 | 3.045 | 3.046 | 0.9903× | 2.011 |
| loop_branch | 28.130 | 10.961 | 10.874 | 2.5663× | 18.753 |
| public_sample | 13.252 | 9.043 | 8.920 | 1.4654× | 8.835 |

- 4/4 正确，2/4 达到 1.5×。几何平均 1.5699×。比值来自脚本的未舍入计时。
- 单独运行的 `make test` 通过，CPU 中位数 8.242 ms，墙钟中位数 8.979 ms。
- Debian 原始报告位于 `reports/bench/20261212T163437.765183Z.json`。本轮未提供新 OJ 成绩。

### R04 · 2026-12-13 00:48（北京时间）

基线 `b7f244814b95`，候选 `751ee05d4f07`。优化包括展开循环内的地址和余数复用、独立计算下标、合并局部整数增量。此次使用原四项测试平台。

| 用例 | 基线均值 (ms) | 候选均值 (ms) | 候选中位数 (ms) | R03 加速比 | R04 加速比 |
|---|---:|---:|---:|---:|---:|
| loop_increment | 10.577 | 3.675 | 3.658 | 1.6310× | 2.8784× |
| array_fill_scan | 2.426 | 2.457 | 2.397 | 0.9903× | 0.9876× |
| loop_branch | 22.236 | 7.896 | 7.885 | 2.5663× | 2.8159× |
| public_sample | 10.331 | 7.235 | 7.157 | 1.4654× | 1.4280× |
| **几何平均** | | | | **1.5699×** | **1.8388×** |

- 4/4 正确。综合加速比相对 R03 增长约 17.1%，主要来自 loop_increment。各轮基线耗时不同，表中使用各轮配对加速比，尚未直接对测两版。
- 数组用例比本轮基线慢 0.031 ms，需结合更长的 array_stream 判断。公开样例加速比下降约 2.6%，可用 `--baseline 4dbdb6c --case public_sample` 直接对测。
- 单独运行的 `make test` 通过，CPU 中位数 6.681 ms，墙钟中位数 7.176 ms。
- Debian 原始报告位于 `reports/bench/20261212T164830.544643Z.json`。

### R04 完整套件复测 · 2026-12-13 01:00（北京时间）

候选 `5e368fd9aafb` 与 `751ee05` 的编译器源码一致。基线 `b7f244814b95`。15 个程序的 114 组输入全部通过，其中 40 组只检查语义。时间为 CPU 毫秒，后三列为独立 C 程序时间除以候选时间。

| 用例 | 基线均值 | 候选均值 | 候选中位数 | 对 Git 基线 | 对 -O0 | 对 -O1 | 对 -O2 |
|---|---:|---:|---:|---:|---:|---:|---:|
| loop_increment | 10.132 | 3.661 | 3.639 | 2.7677× | — | — | — |
| array_fill_scan | 2.447 | 2.430 | 2.417 | 1.0068× | — | — | — |
| loop_branch | 22.426 | 8.040 | 7.878 | 2.7893× | — | — | — |
| public_sample | 10.550 | 7.215 | 7.203 | 1.4622× | — | — | — |
| **核心组几何平均** | | | | **1.8361×** | | | |
| matmul | 73.173 | 49.818 | 48.563 | 1.4688× | 1.4394× | 0.5717× | 0.5528× |
| array_stream | 78.703 | 38.681 | 38.545 | 2.0347× | 1.8787× | 0.7616× | 0.4898× |
| fibonacci | 99.698 | 95.915 | 95.936 | 1.0394× | 0.6254× | 0.3037× | 0.4155× |
| grid_dp | 122.362 | 89.597 | 89.614 | 1.3657× | 1.3720× | 0.8584× | 0.8525× |
| sieve | 56.499 | 51.551 | 45.355 | 1.0960× | 1.1380× | 0.5027× | 0.4900× |
| polynomial | 98.983 | 59.749 | 59.418 | 1.6567× | 1.6490× | 1.4328× | 1.4389× |
| quicksort | 43.014 | 33.179 | 33.154 | 1.2964× | 1.2076× | 0.8101× | 0.8193× |
| **扩展组几何平均** | | | | **1.3892×** | **1.2676×** | **0.6785×** | **0.6615×** |

- 核心组与上次相差 0.0027×。loop_increment 候选及 array_fill_scan 两版低于 5 ms，计时含进程启动。长数组测试相对 C -O0 为 1.8787×。
- CV 超过 5% 的项目有 matmul（基线、候选、-O0）、fibonacci（-O1、-O2）、sieve（全部版本）。fibonacci 是唯一慢于 C -O0 的扩展项目。
- Debian 原始报告位于 `reports/bench/20261212T170007.764677Z.json` 和同名 CSV。此次没有新的 OJ 结果。

## OJ 记录

OJ 加速比由平台按各自 C 参考程序计算，与本地比值分开记录。

| 轮次 | 正确性 | B01 | B02 | B03 | B04 | B05 |
|---|---|---:|---:|---:|---:|---:|
| OJ01 | 50/50 | 0.9149× | 0.9838× | 1.1661× | 0.9577× | 1.0446× |

## 后续记录

每次使用 `scripts/bench_suite.py` 在运行机器的 `reports/bench/` 留下独立 JSON，包括失败记录。汇总表随收到的实测结果更新。请保留输出中的版本号、基准版本及报告路径。

## R05 - 2026-12-13 (Beijing time)

Debian full-suite run, candidate `d0d6eb6652e0`, baseline `b7f244814b95`. Command: `python3 scripts/bench_suite.py --suite all --c-levels 0 1 2`. All 114 correctness inputs across 15 programs passed.

| Program | Baseline mean (ms) | Candidate mean (ms) | Candidate median (ms) | Speedup vs Git baseline |
|---|---:|---:|---:|---:|
| loop_increment | 10.312 | 2.591 | 2.534 | 3.9802x |
| array_fill_scan | 2.513 | 2.448 | 2.418 | 1.0265x |
| loop_branch | 22.284 | 2.557 | 2.545 | 8.7158x |
| public_sample | 10.623 | 7.340 | 7.416 | 1.4472x |
| **Core geometric mean (4 programs)** | | | | **2.6793x** |
| matmul | 72.841 | 50.514 | 50.267 | 1.4420x |
| array_stream | 78.212 | 38.396 | 38.298 | 2.0370x |
| fibonacci | 100.355 | 2.626 | 2.626 | 38.2117x |
| grid_dp | 122.250 | 89.730 | 89.614 | 1.3624x |
| sieve | 47.302 | 43.539 | 37.512 | 1.0864x |
| polynomial | 98.906 | 59.612 | 59.731 | 1.6591x |
| quicksort | 43.622 | 33.567 | 33.093 | 1.2996x |
| **Extended geometric mean (7 programs)** | | | | **2.3167x** |

Against standalone C references, extended geometric means were 2.1135x vs Clang `-O0`, 1.1637x vs `-O1`, and 1.1194x vs `-O2`. Fibonacci improved from 0.6254x vs `-O0` in R04 to 22.7902x in this run after recursive memoization. Its 2.626 ms runtime is below the suite's 5 ms noise threshold. Other noise flags: candidate `loop_increment` and `loop_branch` below 5 ms; both baseline and candidate `array_fill_scan` below 5 ms; CV above 5% for candidate `loop_increment`, baseline/candidate/Clang `-O0` matmul, and all sieve variants. Treat tiny-run speedups and noisy cases as indicative rather than precise.

Report: `reports/bench/20261212T170934.026587Z.json` and matching CSV (Debian checkout; reports are not tracked here).
