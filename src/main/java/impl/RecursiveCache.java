package impl;

import generated.Splc;
import generated.SplcBaseVisitor;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;

/** Memoize completed calls only for a conservative subset of pure integer functions. */
final class RecursiveCache extends SplcBaseVisitor<Void> {
    private final String name;
    private final Set<String> parameters = new HashSet<>();
    private int selfCalls;
    private boolean pure = true;

    private RecursiveCache(String name) {
        this.name = name;
    }

    static RecursiveCache analyze(Splc.FunctionDefContext function) {
        if (function.type().INT() == null || function.parameterList() == null) return null;
        var args = function.parameterList().parameter();
        if (args.size() > 4) return null;
        var cache = new RecursiveCache(function.Identifier().getText());
        for (var arg : args) {
            var decl = arg.variableDecl();
            if (decl.type().INT() == null || !decl.arrayDimension().isEmpty()) return null;
            if (!cache.parameters.add(decl.Identifier().getText())) return null;
        }
        cache.visit(function.block());
        return cache.pure && cache.selfCalls >= 2 ? cache : null;
    }

    @Override public Void visitLocalVarDef(Splc.LocalVarDefContext ctx) {
        pure = false;
        return null;
    }

    @Override public Void visitExpression(Splc.ExpressionContext ctx) {
        if (ctx.ASSIGN() != null || ctx.DOT() != null || ctx.LBRACK() != null) pure = false;
        if (ctx.Identifier() != null) {
            String id = ctx.Identifier().getText();
            if (ctx.LPAREN() != null) {
                if (id.equals(name)) selfCalls++;
                else pure = false; // includes read, write and opaque helper calls
            } else if (!parameters.contains(id)) {
                pure = false; // depends on global data
            }
        }
        return pure ? visitChildren(ctx) : null;
    }

    // Fields: valid bit, result, then the complete tuple of argument values.
    private String tableType() {
        return "[1024 x { i1, i32" + ", i32".repeat(parameters.size()) + " }]";
    }

    void declare(Consumer<String> emit) {
        emit.accept("@memo." + name + " = internal global " + tableType() + " zeroinitializer");
    }

    void lookup(Consumer<String> emit) {
        String hash = "%arg0";
        for (int i = 1; i < parameters.size(); i++) {
            emit.accept("%memo.mix" + i + " = mul i32 " + hash + ", 31");
            hash = "%memo.hash" + i;
            emit.accept(hash + " = xor i32 %memo.mix" + i + ", %arg" + i);
        }
        emit.accept("%memo.index = and i32 " + hash + ", 1023");
        for (int i = 0; i < parameters.size() + 2; i++) {
            emit.accept("%memo.p" + i + " = getelementptr " + tableType() + ", ptr @memo." + name
                    + ", i32 0, i32 %memo.index, i32 " + i);
        }
        emit.accept("%memo.valid = load i1, ptr %memo.p0");
        String match = "%memo.valid";
        for (int i = 0; i < parameters.size(); i++) {
            emit.accept("%memo.k" + i + " = load i32, ptr %memo.p" + (i + 2));
            emit.accept("%memo.eq" + i + " = icmp eq i32 %arg" + i + ", %memo.k" + i);
            emit.accept("%memo.same" + i + " = and i1 " + match + ", %memo.eq" + i);
            match = "%memo.same" + i;
        }
        emit.accept("br i1 " + match + ", label %memo.hit, label %memo.miss");
        emit.accept("memo.hit:");
        emit.accept("%memo.result = load i32, ptr %memo.p1");
        emit.accept("ret i32 %memo.result");
    }

    void remember(Consumer<String> emit, String value) {
        // A recursive child may have overwritten this slot. Publish the full tuple again.
        for (int i = 0; i < parameters.size(); i++) {
            emit.accept("store i32 %arg" + i + ", ptr %memo.p" + (i + 2));
        }
        emit.accept("store i32 " + value + ", ptr %memo.p1");
        emit.accept("store i1 true, ptr %memo.p0");
    }
}
