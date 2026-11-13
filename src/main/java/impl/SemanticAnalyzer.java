package impl;

import framework.project4.ErrorReporter;
import generated.Splc;
import generated.SplcBaseVisitor;
import impl.symbol.*;
import impl.type.*;
import java.util.List;
import java.util.HashSet;
import java.util.Set;
import org.antlr.v4.runtime.Token;

/** Source-order name resolution and type checking for SPL. */
public final class SemanticAnalyzer extends SplcBaseVisitor<Void> {
    private final GlobalScope globalScope = new GlobalScope();
    private Scope currentScope = globalScope;
    private FunctionSymbol currentFunction;
    private final ErrorReporter reporter;

    // A null type represents an erroneous expression. The origin flag is kept
    // separately: an array variable can select assignable elements, but a
    // function result or assignment result cannot.
    private record Expression(Type type, boolean variableOrigin) {}
    private static final Expression ERROR = new Expression(null, false);

    public SemanticAnalyzer(ErrorReporter reporter) { this.reporter = reporter; }
    public GlobalScope getGlobalScope() { return globalScope; }
    public void analyze(Splc.ProgramContext program) { visit(program); }

    private Type resolveType(Splc.TypeContext ctx) {
        if (ctx.INT() != null) return PrimitiveType.INT;
        Type type = globalScope.resolveStruct(ctx.Identifier().getText());
        if (type == null) reporter.undefinedStruct(ctx.Identifier().getSymbol());
        return type;
    }

    private Type resolveDeclaredType(Splc.VariableDeclContext ctx) {
        Type type = resolveType(ctx.type());
        if (type == null) return null;
        List<Splc.ArrayDimensionContext> dimensions = ctx.arrayDimension();
        for (int i = dimensions.size() - 1; i >= 0; i--) {
            type = new ArrayType(type, Integer.parseInt(dimensions.get(i).Number().getText()));
        }
        return type;
    }

    private static boolean sameType(Type a, Type b) {
        if (a == null || b == null) return false;
        if (a == b) return true;
        if (a instanceof ArrayType x && b instanceof ArrayType y) {
            return x.getLength() == y.getLength() && sameType(x.getElementType(), y.getElementType());
        }
        return false;
    }

    private void defineVariable(Splc.VariableDeclContext ctx, Type type) {
        // Preserve the declaration even when its type failed to resolve, so
        // subsequent uses do not produce spurious undeclared-name errors.
        if (!currentScope.define(new VariableSymbol(ctx.Identifier().getText(), type))) {
            reporter.redefinedSymbol(ctx.Identifier().getSymbol());
        }
    }

    @Override public Void visitStructDef(Splc.StructDefContext ctx) {
        String name = ctx.Identifier().getText();
        boolean valid = globalScope.resolveStruct(name) == null;
        if (!valid) reporter.redefinedStruct(ctx.Identifier().getSymbol());
        StructType type = new StructType(name);
        Set<String> names = new HashSet<>();
        for (Splc.FieldDefContext field : ctx.fieldDef()) {
            Splc.VariableDeclContext decl = field.variableDecl();
            Type memberType = resolveDeclaredType(decl);
            if (!names.add(decl.Identifier().getText())) {
                reporter.duplicateMember(decl.Identifier().getSymbol());
                valid = false;
            } else if (memberType != null) {
                type.defineMember(new VariableSymbol(decl.Identifier().getText(), memberType));
            }
            if (memberType == null) valid = false;
        }
        if (valid) globalScope.defineStruct(type);
        return null;
    }

    @Override public Void visitGlobalVarDef(Splc.GlobalVarDefContext ctx) {
        defineVariable(ctx.variableDecl(), resolveDeclaredType(ctx.variableDecl()));
        return null;
    }

    @Override public Void visitFunctionDef(Splc.FunctionDefContext ctx) {
        FunctionSymbol function = new FunctionSymbol(ctx.Identifier().getText(), resolveType(ctx.type()), globalScope);
        if (!globalScope.define(function)) reporter.redefinedSymbol(ctx.Identifier().getSymbol());
        Scope previousScope = currentScope;
        FunctionSymbol previousFunction = currentFunction;
        currentScope = function;
        currentFunction = function;
        if (ctx.parameterList() != null) {
            for (Splc.ParameterContext parameter : ctx.parameterList().parameter()) {
                Splc.VariableDeclContext decl = parameter.variableDecl();
                VariableSymbol symbol = new VariableSymbol(decl.Identifier().getText(), resolveDeclaredType(decl));
                if (!function.addParameter(symbol)) reporter.redefinedSymbol(decl.Identifier().getSymbol());
            }
        }
        // Parameters and the outermost body share the same scope.
        for (Splc.StatementContext statement : ctx.block().statement()) visit(statement);
        currentScope = previousScope;
        currentFunction = previousFunction;
        return null;
    }

    @Override public Void visitBlock(Splc.BlockContext ctx) {
        Scope previous = currentScope;
        currentScope = new Scope(previous);
        for (Splc.StatementContext statement : ctx.statement()) visit(statement);
        currentScope = previous;
        return null;
    }

    @Override public Void visitLocalVarDef(Splc.LocalVarDefContext ctx) {
        Type type = resolveDeclaredType(ctx.variableDecl());
        defineVariable(ctx.variableDecl(), type);
        if (ctx.expression() != null) {
            Expression value = expression(ctx.expression());
            if (type instanceof ArrayType) {
                reporter.arrayInitializerNotSupported(ctx.variableDecl().Identifier().getSymbol());
            } else if (type != null && value.type != null && !sameType(type, value.type)) {
                reporter.typeMismatch(ctx.ASSIGN().getSymbol());
            }
        }
        return null;
    }

    @Override public Void visitReturnStatement(Splc.ReturnStatementContext ctx) {
        Expression value = expression(ctx.expression());
        Type expected = currentFunction.getType();
        if (expected != null && value.type != null && !sameType(expected, value.type)) {
            reporter.typeMismatch(ctx.RETURN().getSymbol());
        }
        return null;
    }

    private void condition(Splc.ExpressionContext ctx, Token keyword) {
        Expression value = expression(ctx);
        if (value.type != null && value.type != PrimitiveType.INT) reporter.badConditionType(keyword);
    }

    @Override public Void visitIfStatement(Splc.IfStatementContext ctx) {
        condition(ctx.expression(), ctx.IF().getSymbol());
        for (Splc.BlockContext block : ctx.block()) visit(block);
        return null;
    }

    @Override public Void visitWhileStatement(Splc.WhileStatementContext ctx) {
        condition(ctx.expression(), ctx.WHILE().getSymbol());
        visit(ctx.block());
        return null;
    }

    @Override public Void visitExpression(Splc.ExpressionContext ctx) {
        expression(ctx);
        return null;
    }

    private Expression expression(Splc.ExpressionContext ctx) {
        if (ctx.Number() != null) return new Expression(PrimitiveType.INT, false);
        if (ctx.Identifier() != null && ctx.expression().isEmpty()) {
            Token identifier = ctx.Identifier().getSymbol();
            Symbol symbol = currentScope.resolve(identifier.getText());
            boolean call = ctx.LPAREN() != null;
            if (symbol == null) reporter.undeclaredIdentifier(identifier);
            else if (call && !(symbol instanceof FunctionSymbol)) reporter.notFunction(identifier);
            else if (!call && !(symbol instanceof VariableSymbol)) reporter.notVariable(identifier);
            if (!call) return symbol instanceof VariableSymbol ? new Expression(symbol.getType(), true) : ERROR;
            List<Splc.ExpressionContext> args = ctx.argumentList() == null ? List.of() : ctx.argumentList().expression();
            FunctionSymbol function = symbol instanceof FunctionSymbol f ? f : null;
            boolean countMatches = function != null && args.size() == function.getParameters().size();
            boolean valid = function != null;
            if (function != null && !countMatches) {
                reporter.badArgumentCount(identifier);
                valid = false;
            }
            for (int i = 0; i < args.size(); i++) {
                Expression arg = expression(args.get(i));
                if (arg.type == null) valid = false;
                if (countMatches) {
                    Type expected = function.getParameters().get(i).getType();
                    if (expected == null) valid = false;
                    else if (arg.type != null && !sameType(expected, arg.type)) {
                        reporter.badArgumentType(args.get(i).getStart());
                        valid = false;
                    }
                }
            }
            return valid ? new Expression(function.getType(), false) : ERROR;
        }
        Expression left = expression(ctx.expression(0));
        if (ctx.LBRACK() != null) {
            Expression index = expression(ctx.expression(1));
            boolean valid = left.type != null && index.type != null;
            if (left.type != null && !(left.type instanceof ArrayType)) {
                reporter.expectedArray(ctx.LBRACK().getSymbol());
                valid = false;
            }
            if (index.type != null && index.type != PrimitiveType.INT) {
                reporter.badIndexType(ctx.LBRACK().getSymbol());
                valid = false;
            }
            return valid ? new Expression(((ArrayType) left.type).getElementType(), left.variableOrigin) : ERROR;
        }
        if (ctx.DOT() != null) {
            if (left.type == null) return ERROR;
            if (!(left.type instanceof StructType struct)) {
                reporter.expectedStruct(ctx.DOT().getSymbol());
                return ERROR;
            }
            VariableSymbol member = struct.resolveMember(ctx.Identifier().getText());
            if (member == null) {
                reporter.unknownMember(ctx.Identifier().getSymbol());
                return ERROR;
            }
            return new Expression(member.getType(), left.variableOrigin);
        }
        if (ctx.LPAREN() != null) return left;
        if (ctx.expression().size() == 1) {
            if (left.type == null) return ERROR;
            if (left.type != PrimitiveType.INT) {
                reporter.badUnaryOperand(ctx.getStart());
                return ERROR;
            }
            return new Expression(PrimitiveType.INT, false);
        }
        Token operator = ((org.antlr.v4.runtime.tree.TerminalNode) ctx.getChild(1)).getSymbol();
        Expression right = expression(ctx.expression(1));
        if (ctx.ASSIGN() != null) {
            if (left.type == null) return ERROR;
            if (!left.variableOrigin || left.type instanceof ArrayType) {
                reporter.invalidAssignmentTarget(operator);
                return ERROR;
            }
            if (right.type == null) return ERROR;
            if (!sameType(left.type, right.type)) {
                reporter.typeMismatch(operator);
                return ERROR;
            }
            return new Expression(left.type, false);
        }
        if (left.type == null || right.type == null) return ERROR;
        if (left.type != PrimitiveType.INT || right.type != PrimitiveType.INT) {
            reporter.badBinaryOperand(operator);
            return ERROR;
        }
        return new Expression(PrimitiveType.INT, false);
    }
}
