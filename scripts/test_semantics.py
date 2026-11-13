#!/usr/bin/env python3
"""Additional specification regressions. Run after `make build`."""
from pathlib import Path
import subprocess

ROOT = Path(__file__).resolve().parents[1]
PREFIX = 'struct P { int x; int a[2]; };\nstruct Q { int x; };\n'
CASES = []


def case(name, source, *errors):
    CASES.append((name, source, list(errors)))


case('all operators', '''int f(int x, int y) {
 int z = +x + -y + !x;
 z = x^y + x*y + x/y + x%y - y;
 z = (x<y)+(x<=y)+(x>y)+(x>=y)+(x==y)+(x!=y)+(x&&y)+(x||y);
 return z;
}''')
case('recursion and self initializer', 'int f(int x) { int y = y; return f(x); }')
case('nested shadowing', 'int x; int f(int x) { { int x; x = 1; } return x; }')
case('separate namespaces', 'struct P { int P; }; int P; int f() { struct P p; return p.P; }')
case('array parameters', 'int f(int a[2][3]) { return a[0][0]; } int g() { int a[2][3]; return f(a); }')
case('struct returns and nested access', PREFIX + '''struct P f() { struct P p; return p; }
struct R { struct P p[2]; };
int g() { struct R r; struct P p = f(); (r.p[0]).a[1] = 2; p = r.p[1]; return f().x; }''')
case('unary operators', PREFIX + 'int f() { struct P p; +p; -p; !p; return 0; }',
     ('BAD_UNARY_OPERAND', 2, '+'), ('BAD_UNARY_OPERAND', 2, '-'), ('BAD_UNARY_OPERAND', 2, '!'))
case('binary types', PREFIX + 'int f() { struct P p; p+1; 1==p; p&&p; return 0; }',
     ('BAD_BINARY_OPERAND', 2, '+'), ('BAD_BINARY_OPERAND', 2, '=='), ('BAD_BINARY_OPERAND', 2, '&&'))
case('symbol kinds', 'int f() { return 0; } int g() { int x; f; x(); return 0; }',
     ('NOT_VARIABLE', 0, 'f'), ('NOT_FUNCTION', 0, 'x'))
case('array independent checks', PREFIX + 'int f() { struct P p; int x; x[p]; return 0; }',
     ('EXPECTED_ARRAY', 2, '['), ('BAD_INDEX_TYPE', 2, '['))
case('members', PREFIX + 'int f() { int x; struct P p; x.x; p.no; return 0; }',
     ('EXPECTED_STRUCT', 2, '.'), ('UNKNOWN_MEMBER', 2, 'no'))
case('assignment targets', PREFIX + '''struct P f() { struct P p; return p; }
int g() { int a[2][2]; int x; struct P p;
 a = 1; a[0] = 1; p.a = 1; 10 = p; (x+1) = p; f().x = 1; (x=1) = 2;
 return 0; }''', *[('INVALID_ASSIGNMENT_TARGET', 4, '=')] * 7)
case('nominal struct equality', PREFIX + 'int f() { struct P p; struct Q q; p = q; return p; }',
     ('TYPE_MISMATCH', 2, '='), ('TYPE_MISMATCH', 2, 'return'))
case('initializers and conditions', PREFIX + 'int f() { int a[2]; int b[2] = a; struct P p; int x = p; if(p) {} while(a) {} return 0; }',
     ('ARRAY_INITIALIZER_NOT_SUPPORTED', 2, 'b'), ('TYPE_MISMATCH', 2, '='),
     ('BAD_CONDITION_TYPE', 2, 'if'), ('BAD_CONDITION_TYPE', 2, 'while'))
case('argument count still visits arguments', 'int f(int x) { return x; } int g() { f(missing, absent); return 0; }',
     ('BAD_ARGUMENT_COUNT', 0, 'f'), ('UNDECLARED_IDENTIFIER', 0, 'missing'), ('UNDECLARED_IDENTIFIER', 0, 'absent'))
case('array dimensions differ', 'int f(int a[2][3]) { return 0; } int g() { int a[3][2]; f(a); return 0; }',
     ('BAD_ARGUMENT_TYPE', 0, 'a'))
case('multiple argument mismatches', PREFIX + 'int f(int x, int y) { return 0; } int g() { struct P p; f((p), p); return 0; }',
     ('BAD_ARGUMENT_TYPE', 2, '('), ('BAD_ARGUMENT_TYPE', 2, 'p'))
case('error propagation', '''int f() {
 return missing + 1;
 if (absent.x[unknown]) { undeclared(alsoMissing); }
 (notHere + 1) = stillMissing;
}''', ('UNDECLARED_IDENTIFIER', 1, 'missing'), ('UNDECLARED_IDENTIFIER', 2, 'absent'),
     ('UNDECLARED_IDENTIFIER', 2, 'unknown'), ('UNDECLARED_IDENTIFIER', 2, 'undeclared'),
     ('UNDECLARED_IDENTIFIER', 2, 'alsoMissing'), ('UNDECLARED_IDENTIFIER', 3, 'notHere'),
     ('UNDECLARED_IDENTIFIER', 3, 'stillMissing'))
case('bad expressions suppress enclosing checks', PREFIX + 'int f() { struct P p; return -(p + 1); }',
     ('BAD_BINARY_OPERAND', 2, '+'))
case('declaration order', 'int f() { return g(); } int g() { return 1; }',
     ('UNDECLARED_IDENTIFIER', 0, 'g'))
case('duplicate declarations', 'int x; int x; int f(int a, int a) { int a; { int a; } return 0; }',
     ('REDEFINED_SYMBOL', 0, 'x'), ('REDEFINED_SYMBOL', 0, 'a'), ('REDEFINED_SYMBOL', 0, 'a'))
case('invalid struct not registered', 'struct P { int x; int x; };\nstruct P p;',
     ('DUPLICATE_MEMBER', 0, 'x'), ('UNDEFINED_STRUCT', 1, 'P'))
case('incomplete self type', 'struct P { struct P p; };', ('UNDEFINED_STRUCT', 0, 'P'))
case('struct redefinition preserves identity', 'struct P { int x; };\nstruct P { int y; };\nint f() { struct P p; return p.x; }',
     ('REDEFINED_STRUCT', 1, 'P'))
case('array initializer independent error', 'int f() { int a[2] = missing; return 0; }',
     ('UNDECLARED_IDENTIFIER', 0, 'missing'), ('ARRAY_INITIALIZER_NOT_SUPPORTED', 0, 'a'))

for name, source, errors in CASES:
    result = subprocess.run(['java', '-cp', 'target/project4.jar:libs/antlr-4.13.2-complete.jar', 'Main'],
                            input=source, text=True, capture_output=True, cwd=ROOT, check=True)
    lines = result.stdout.splitlines()
    if errors:
        expected = [f'Error {kind} at Line {line}: {token}' for kind, line, token in errors]
        assert lines == expected, f'{name}\nexpected: {expected}\nactual: {lines}\nstderr: {result.stderr}'
    else:
        assert lines and lines[0] == 'OK', f'{name}: {lines}'
    print(f'[PASS] {name}')

# Verify declaration order and complete type formatting independently of errors.
source = 'int z[2][3]; struct P { int y[3]; int x; }; struct P p; int f(int a[2][3]) { return 0; }'
result = subprocess.run(['java', '-cp', 'target/project4.jar:libs/antlr-4.13.2-complete.jar', 'Main'],
                        input=source, text=True, capture_output=True, cwd=ROOT, check=True)
assert result.stdout == 'OK\nStruct P\n  Field y: int[3]\n  Field x: int\nVariable z: int[2][3]\nVariable p: struct P\nFunction f(int[2][3] a): int\n'
print(f'Result: {len(CASES) + 1} / {len(CASES) + 1} passed')
