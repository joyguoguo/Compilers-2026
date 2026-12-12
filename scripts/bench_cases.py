"""Deterministic test vectors. All reference calculations run outside timing."""
from math import comb, isqrt
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1] / "benchmarks"
MOD = 1_000_003


def matmul(n):
    # Sum (i+1)*C[i,j] by factoring the sums over i and j for each k.
    return sum(sum((i + 1) * ((7*i + k) % 11) for i in range(n))
               * sum((k + 5*j) % 13 for j in range(n)) for k in range(n)) % MOD


def stream(n, passes):
    def prefix(size):
        blocks, tail = divmod(size, 251)
        return blocks * 251 * 125 + tail * (tail - 1) // 2
    return sum(prefix(n + r) - prefix(r) for r in range(passes)) % MOD


def fibonacci(n):
    a, b = 0, 1
    for _ in range(n):
        a, b = b, a + b
    return a


def sieve(n):
    flags = bytearray([1]) * (n + 1)
    for p in range(2, isqrt(n) + 1):
        if flags[p]:
            flags[p*p::p] = bytes((n - p*p) // p + 1)
    return sum(flags[2:])


def polynomial(n):
    values = [3*x**4 - 7*x**3 + 11*x*x - 13*x + 17 for x in range(101)]
    blocks, tail = divmod(n, 101)
    return (blocks * sum(values) + sum(values[:tail])) % MOD


def quicksort(n, seed):
    values = []
    for _ in range(n):
        seed = (seed * 251 + 17) % 65521
        values.append(seed)
    return sum(x * (i % 997 + 1) for i, x in enumerate(sorted(values))) % MOD


def quotient(x, d):
    # SPL and C round towards zero. Python // rounds towards negative infinity.
    return (1 if x >= 0 else -1) * (abs(x) // d)


def rem(x, d):
    return x - quotient(x, d) * d


def signed_math(x):
    out = [x, rem(x, 2)]
    for d in (8, 97, 100003, 2147483647):
        out.extend((quotient(x, d), rem(x, d)))
    return [*out, int(x % 16 == 0)]


def loop_tail(start, end):
    total = sum(rem(i, 3) + rem(i, 17) for i in range(start, end))
    n = max(0, min(31, end))
    return [max(start, end), total, n // 2 + 2 * (n % 2),
            sum(i % 3 + i % 17 for i in range(n))]


def short_circuit(x, y):
    a = y if x else 5
    b = 0 if not x and y else 7
    return [int(bool(x and y)), a, b, int(bool(x or y)), a + b + (41 if x else 0)]


def alias_struct(x):
    return [0, 3 - x, 7 + 3 * (x + 3), 3 * x + 3]


def singles(values):
    return [(v,) for v in values]


# The final input of each performance program is also the timing workload.
SIZES = [0, 1, 2, 7, 8, 9, 15, 16, 33]
PERFORMANCE = {
    "matmul": (matmul, singles([*SIZES, 320])),
    "array_stream": (stream, [(n, r) for r, n in enumerate(SIZES)] + [(262144, 96)]),
    "fibonacci": (fibonacci, singles([0, 1, 2, 3, 5, 8, 12, 17, 23, 35])),
    "grid_dp": (lambda r, c: comb(r + c, r) % MOD,
                [(0, 0), (0, 9), (1, 0), (1, 1), (3, 5), (7, 8), (8, 9),
                 (13, 11), (32, 65), (4096, 4096)]),
    "sieve": (sieve, singles([0, 1, 2, 3, 4, 17, 49, 97, 1024, 4000000])),
    "polynomial": (polynomial, singles([0, 1, 7, 8, 9, 100, 101, 102, 999, 16000000])),
    "quicksort": (quicksort, [(n, 7*i) for i, n in enumerate(SIZES)] + [(262144, 31)]),
}
CHECKS = {
    "signed_math": (signed_math, singles([-2147483648, -2147483647, -100003, -97, -16,
                                         -1, 0, 1, 100003, 2147483647])),
    "loop_tail": (loop_tail, [(2, 0), (0, 0), (0, 1), (0, 7), (0, 8), (0, 9), (-9, 10),
                              (0, 33), (-2147483648, -2147483631), (2147483630, 2147483647)]),
    "short_circuit": (short_circuit, [(0, 0), (0, 1), (1, 0), (1, 1), (-1, 0),
                                      (0, -3), (-3, 2), (2, -3), (-5, -7), (11, 42)]),
    "alias_struct": (alias_struct, singles([-999, -8, -3, -1, 0, 1, 2, 3, 17, 999])),
}


def encode(values):
    return "".join(f"{v}\n" for v in values).encode("ascii")


def extra_cases(group, only=None):
    programs = CHECKS if group == "checks" else PERFORMANCE
    for name, (oracle, inputs) in programs.items():
        if only and name != only:
            continue
        vectors = []
        for args in inputs:
            expected = oracle(*args)
            if isinstance(expected, int):
                expected = [expected]
            vectors.append((encode(args), encode(expected)))
        yield {"name": name, "group": group, "source": ROOT / group / (name + ".spl"),
               "vectors": vectors}
