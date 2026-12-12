# Project 6 本地测试平台

在 Debian 项目根目录运行。需要课程工具链、Python 3.10+ 和可读取基线提交的 Git 仓库。只使用 Python 标准库。所有运行都在本地完成。

## 常用命令

```bash
export ANTLR_JAR="$HOME/tools/antlr/antlr-4.13.2-complete.jar"

# 第一轮先做候选编译器的全部正确性检查
python3 scripts/bench_suite.py --suite all --check-only

# 完整对照。自动先检查正确性，再开始计时
python3 scripts/bench_suite.py --suite all

# 快速重测原四项，保持 R03 的目标口径
python3 scripts/bench_suite.py

# 仅测矩阵乘法，并查看三档独立 C 对照
python3 scripts/bench_suite.py --suite extended --case matmul --c-levels 0 1 2

# 查看本轮相对上一次编译器的变化
python3 scripts/bench_suite.py --suite all --baseline 4dbdb6c --rounds 20
```

脚本自行执行 `make build`。课程的 `make test` 另含公开测试文件和协议检查，可在提交前单独执行。运行日志见 [HISTORY.md](HISTORY.md)。

## 哪些结果可以比较

| `--suite` | 程序 / 输入 | 计时与对照 |
|---|---:|---|
| `core`（默认） | 4 / 4 | 原四项，候选与 Git 基线对比 |
| `checks` | 4 / 40 | 仅检查候选代码的输出 |
| `extended` | 7 / 70 | 主程序各 10 组输入，最后一组计时。候选与 Git 基线、独立 C 程序对比 |
| `all` | 15 / 114 | 先检查全部输入，再分组计时，保留两份独立汇总 |

- **综合目标**只看原四项相对 `b7f2448` 的几何平均。2.3× 达标，3.5× 为冲刺目标。单项、不同基线、自定义清单或改过的原始用例仅作对比。速度目标与正确性分别报告。
- **扩展组**使用 SPL 与 C 语义一致的子集。脚本给同一份源码补上读写函数声明，临时生成 C 文件并用 Clang 编译。默认 `-O0`，可通过 `--c-levels 0 1 2` 增加对照。只有独立 C 对照能使用更高优化级别。候选与 Git 基线生成的 IR 始终用 `opt-19 -passes=verify` 验证，之后用 `clang-19 -O0` 编译。
- **加速比**为相应对照的平均 CPU 时间除以候选平均 CPU 时间。大于 1 表示候选更快。每一组、每一种对照都单独计算几何平均。结果不预测课程隐藏题排名。
- **计时**默认预热 2 轮，计时 10 轮。可传 `--warmups 3 --rounds 20`。所有可执行程序在同一逻辑 CPU 串行运行，每轮轮换起始顺序。可用 `--cpu N` 指定系统允许的核心。CPU 时间只包括本机可执行程序，含进程启动、输入输出和运行库，编译和 Python 参考计算不计入。每次运行均校验标准输出。
- **波动**以 CPU 时间样本标准差除以均值计算（CV）。脚本标记均值低于 5 ms 或 CV 超过 5% 的项目。这是本地诊断提示。遇到波动可以在更空闲的机器上增加轮数。原有的短数组用例可交叉参考 `array_stream`。

## 新负载与正确性

| 程序 | 最后一组规模或覆盖点 | 独立预期结果 |
|---|---|---|
| matmul | 320 × 320 整数矩阵乘法 | 按内维分解加权行列和 |
| array_stream | 262144 个元素，96 轮写入和扫描 | 取模周期前缀和 |
| fibonacci | 递归计算第 35 项 | 迭代递推 |
| grid_dp | 4096 × 4096 网格路径 | 组合数取模 |
| sieve | 筛选至 400 万 | Python 字节数组筛 |
| polynomial | 1600 万次多项式求值 | 展开多项式并按周期求和 |
| quicksort | 262144 个确定性伪随机整数 | Python 排序后加权校验，SPL 另查是否有逆序 |
| signed_math | 整数上下界、负数除法和余数 | 向零截断的商和余数 |
| loop_tail | 零迭代、展开尾部、跨零、接近有符号边界 | 直接求和 |
| short_circuit | 短路求值、副作用、局部变量遮蔽 | 推导赋值和调用次数 |
| alias_struct | 同一数组作为两个实参、结构体字段、全局变量 | 代数公式 |

用例均为本地自编。数值循环和预热方式参考了 [PolyBench/C](https://github.com/ferrandi/PolyBenchC) 和 [Embench](https://github.com/embench/embench-iot) 的设计思路。完整输入和参考计算见 [bench_cases.py](../scripts/bench_cases.py)。添加扩展程序时在 `extended/` 或 `checks/` 新增 SPL 源码，并在对应字典中登记参考函数和输入。性能程序需遵循 C 兼容子集，避免整型溢出、求值顺序依赖和 SPL 独有的幂运算。单次程序超时默认为 60 秒，可传 `--timeout` 调整。

## 报告与排错

每次构建或测量都会在 Debian 的 `reports/bench/` 生成以 UTC 时间命名的 JSON。它记录版本、未提交修改、源码哈希、检查进度、机器和工具信息、每轮 CPU 与墙钟时间、各对照加速比、波动和分组结果。可用 `--output reports/latest.json` 额外保存副本。计时结果另存同名 CSV，每行代表某个程序的一个编译版本。

遇到错误会停止并返回非零退出码。用例执行失败时，查看 `[DIAGNOSTICS]` 指向的目录。里面有当前源码、输入、预期输出和已生成的 LLVM IR。编译失败时留存最后一组输入供复现。只重跑失败程序可使用：

```bash
python3 scripts/bench_suite.py --suite all --case loop_tail --check-only
```

报告保留在运行机器上，不纳入 Git 或课程提交包。
