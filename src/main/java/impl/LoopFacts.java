package impl;

import generated.Splc;
import generated.SplcBaseVisitor;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Conservative information about writes in a loop condition and body.
 * Shadowed names may cause extra phis but cannot hide a write to an outer local.
 */
final class LoopFacts extends SplcBaseVisitor<Void> {
    final Map<String, Integer> writes = new LinkedHashMap<>();
    final Set<String> declared = new HashSet<>();
    boolean complex;
    int cost;

    @Override public Void visitExpression(Splc.ExpressionContext ctx) {
        cost++;
        if (ctx.ASSIGN() != null) {
            var lhs = ctx.expression(0);
            while (lhs.LPAREN() != null && lhs.Identifier() == null) lhs = lhs.expression(0);
            if (lhs.Identifier() != null && lhs.getChildCount() == 1) {
                writes.merge(lhs.Identifier().getText(), 1, Integer::sum);
            }
        }
        if (ctx.Identifier() != null && ctx.LPAREN() != null) complex = true;
        return visitChildren(ctx);
    }

    @Override public Void visitLocalVarDef(Splc.LocalVarDefContext ctx) {
        var var = ctx.variableDecl();
        declared.add(var.Identifier().getText());
        if (!var.arrayDimension().isEmpty() || var.type().INT() == null) complex = true;
        return visitChildren(ctx);
    }

    @Override public Void visitWhileStatement(Splc.WhileStatementContext ctx) {
        complex = true;
        return visitChildren(ctx);
    }

    @Override public Void visitReturnStatement(Splc.ReturnStatementContext ctx) {
        complex = true;
        return visitChildren(ctx);
    }
}
