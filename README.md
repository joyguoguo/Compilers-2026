# CS323 Project 6：SPL 编译与优化

本项目将 SPL 源程序解析并翻译为 LLVM IR，再由 LLVM 工具链生成可执行程序。Project 6 的重点是在保持 SPL 程序行为正确的前提下优化生成代码，并用课程 OJ 和本地基准测试评估结果。

## 编译流程

1. `SplLexer.g4` 定义词法规则，`Splc.g4` 定义 SPL 语法。
2. ANTLR 根据语法生成 Java lexer、parser 和 visitor。
3. `src/main/java/impl/IRGenerator.java` 遍历语法树并生成 LLVM IR。
4. `Main.java` 驱动解析和 IR 生成；`runtime/runtime.c` 提供 `read`、`write` 等运行时支持。
5. 本地测试用 LLVM verifier 检查 IR，再由 Clang 编译和运行。

## 实现与优化内容

- 从 Project 5 迁移 SPL 语法和 IR 生成器，并通过两遍登记全局变量、结构体和函数，使前向函数调用可解析。
- 为局部整数变量使用 SSA 值表示，在控制流汇合处生成 `phi` 节点；对短路逻辑、分支和循环维护控制流及局部值。
- 对纯常量表达式做编译期折叠；对常量除数的除法和取模生成乘法、移位等替代序列，并对 2 的幂简化。
- 对满足保守条件的计数循环做展开；在证明循环形态和更新规则安全时，合并循环内局部整数增量，减少迭代和分支开销。
- 在已展开的数组循环中复用数组基址、元素地址和可复用的余数计算。
- 对符合严格纯函数条件的自递归整数函数生成参数元组校验的记忆化缓存。递归结果只在函数满足无全局依赖、无写操作等条件时缓存。
- 增加本地 benchmark 平台：多组正确性输入、Git 基线配对计时、独立 C/Clang 优化级别对照、JSON/CSV 报告及噪声提示。

这些转换都有适用条件，不会对任意循环、函数或表达式盲目优化。当前测试覆盖不等同于课程隐藏用例的完整证明。

## 构建和测试

Debian 环境需要 JDK 17+、Python 3、课程 LLVM/Clang 工具链和 ANTLR 4 complete JAR。示例命令：

```bash
cd ~/Compilers-2026
export ANTLR_JAR="$HOME/tools/antlr/antlr-4.13.2-complete.jar"

# 编译
make build

# 课程公开样例、协议和本机运行时间
make test

# 所有本地正确性输入和性能测试，附 Clang -O0/-O1/-O2 对照
python3 scripts/bench_suite.py --suite all --c-levels 0 1 2

# 生成网络测试要上传的源码包
make handin
unzip -l submission.zip
```

`make test` 的 CPU 时间包含可执行程序启动、运行库和 I/O，不能直接视为纯计算时间。benchmark 默认预热 2 轮、测量 10 轮；程序运行时间低于 5 ms 或变异系数 CV 超过 5% 时会提示噪声。不同机器、系统负载、工具链之间的绝对时间不可直接比较。完整规则见 [benchmarks/README.md](benchmarks/README.md)，逐轮数据见 [benchmarks/HISTORY.md](benchmarks/HISTORY.md)。

## Benchmark 设计

`scripts/bench_suite.py` 将测试分为三部分：

| 组别 | 程序数 | 输入数 | 用途 |
|---|---:|---:|---|
| Core | 4 | 4 | 原始四个性能负载，用来计算课程项目的本地综合目标 |
| Checks | 4 | 40 | 检查负数、溢出边界附近、循环尾部、短路和别名等语义 |
| Extended | 7 | 70 | 矩阵乘法、数组流、Fibonacci、网格 DP、筛法、多项式和快速排序 |
| **All** | **15** | **114** | 先检查所有输入，再测性能负载 |

Git 基线为 `b7f244814b95`。Core 几何平均加速比用该基线的 CPU 平均时间除以候选平均时间，2.3× 是本地目标，3.5× 是冲刺目标。Extended 组还与使用 Clang `-O0/-O1/-O2` 的独立 C 程序比较。测试平台结果用于定位优化方向，不代表 OJ 评分公式或隐藏测试成绩。

## OJ 结果

以下成绩来自此前上传的 `submission.zip`：

| 正确性 | B01 | B02 | B03 | B04 | B05 |
|---:|---:|---:|---:|---:|---:|
| 50/50 | 1.5770× | 1.1843× | 1.2403× | 1.0781× | 1.2801× |

OJ 各项均通过。B01–B05 的加速比由课程平台计算，与本地 benchmark 的基线和计时方法不同。

## 本地测试结果

Debian 上最近一次完整套件输出报告候选 `2951a9afac99`，基线 `b7f244814b95`：114/114 个输入通过。对应报告位于 Debian 项目的 `reports/bench/20261212T172307.503012Z.json` 和同名 CSV。

| 指标 | R05 候选 `d0d6eb6652e0` | 最近一次 `2951a9afac99` |
|---|---:|---:|
| Core 对 Git 基线几何平均 | 2.6793× | 2.5814× |
| Extended 对 Git 基线几何平均 | 2.3167× | 2.3499× |
| Extended 对 Clang `-O0` | 2.1135× | 2.1403× |
| Extended 对 Clang `-O1` | 1.1637× | 1.1439× |
| Extended 对 Clang `-O2` | 1.1194× | 1.1088× |
| `make test` public sample CPU 中位数 | 6.681 ms（R04，候选 `751ee05d4f07`） | 8.440 ms（最近一次） |

最近一轮 Core 仍高于 2.3×目标。其基线和候选的绝对时间均明显高于 R05，且多项 CV 超过 5%；因此 sample 的 8.440 ms 不能单独说明代码变慢。Benchmark 中 public sample 对 Git 基线为 1.4398×，R05 为 1.4472×，两者接近。`make test` 的 6.681 ms 与 8.440 ms 来自不同测试轮次和机器负载，不适合直接比较。Fibonacci 的候选时间约 3 ms，包含启动开销，超高加速比不宜过度解读。

## 如何继续尝试优化

1. 先固定候选版本和基线，在同一 Debian 机器运行完整 benchmark；正确性未通过时不要比较速度。
2. 找到耗时高且结果稳定的负载，再查看对应 SPL 和生成的 LLVM IR，定位重复的分支、内存读写、下标运算或昂贵运算。
3. 每次只引入一种转换，并写清楚它成立的语义条件。整数溢出、负数除法/取模、短路副作用、别名和循环边界都可能让看似有效的变换不正确。
4. 跑 `make test` 和 `python3 scripts/bench_suite.py --suite all --c-levels 0 1 2`。记录候选 commit、基线、正确性结果、均值/中位数、加速比和噪声标志。
5. 如果综合收益不稳定或回退，就撤销该优化；只有正确性和性能都有证据后再生成 `submission.zip` 并提交 OJ。

## 提交包

`make handin` 生成项目根目录下的 `submission.zip`。脚本只打包 `Splc.g4` 和 `src/main/java/impl/` 下的 Java 文件（包括辅助优化类），不会把 benchmark、测试数据或整个 `target/` 目录上传。上传前可用 `unzip -l submission.zip` 检查文件清单。
