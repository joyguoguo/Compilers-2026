package impl;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import generated.Splc;
import generated.SplcBaseVisitor;
/** Student-controlled implementation. The Visitor and StringBuilder are optional. */
public class IRGenerator extends SplcBaseVisitor<Void> {
    // OPTIONAL: you may remove, replace, or split this buffer.
    private final StringBuilder ir = new StringBuilder();

    //存三种类型的type
    private Map<String, Splc.StructDefContext> structTable
            = new LinkedHashMap<>();

    private Map<String, Splc.VariableDeclContext> globalTable
            = new LinkedHashMap<>();

    private Map<String, Splc.FunctionDefContext> functionTable
            = new LinkedHashMap<>();

    private int tempCount = 0;
    private int labelCount = 0;
    // Values known within the current basic block; never carried across CFG edges.
    private final Map<String, String> blockValues = new LinkedHashMap<>();
    //用来追踪模块是否结束，防止return后继续生成代码
    private boolean currentBlockTerminated = false;
    private String currentLabel;
    private String currentReturnType;
    private void emitLabel(String label) {
        emit(label + ":");
        currentLabel = label;
        currentBlockTerminated = false;
        blockValues.clear();
    }
    private String newLabel(String prefix){
        return (prefix + labelCount++);
    }

    //用于解析数组的下一层的元素的type
    private String emitElementType(String type) {
        int start = type.indexOf(" x ") + 3;
        int end = type.lastIndexOf("]");
        String result = type.substring(start, end);
        return result;
    }

    //用于解析当前expression的type，包含数组，结构体，普通类型
    private String emitExpressionType(Splc.ExpressionContext ctx) {

        if (ctx.LBRACK() != null) {
            return emitElementType(
                    emitExpressionType(ctx.expression(0))
            );
        }
        if (ctx.DOT() != null) {
            String structType = emitExpressionType(ctx.expression(0));
            String structName = structType.replace("%struct.", "");
            String fieldName = ctx.Identifier().getText();
            return emitFieldType(structName, fieldName);
        }

        if (ctx.LPAREN() != null) {
            return emitExpressionType(ctx.expression(0));
        }

        String name = ctx.Identifier().getText();
        return emitType(name);
    }

    private String emitType(String name) {
        for (Map<String, String> scope : typeScopes) {
            if (scope.get(name) != null) {
                return scope.get(name);
            }
        }
        if (globalTable.containsKey(name)) {
            return emitType(globalTable.get(name));
        }
        return null;
    }

    Deque<Map<String, String>> scopes = new ArrayDeque<>();
    Deque<Map<String, String>> typeScopes = new ArrayDeque<>();

    
    //查找结构体和数组的地址
    private String emitAddress(Splc.ExpressionContext ctx) {
        Splc.ExpressionContext base = ctx.expression(0);
        String address;
        if (base.DOT() != null) {
            address = emitStructAddress(base);
        }
        else if (base.LBRACK() != null) {
            address = emitAddress(base);
        } else {
            address = emitAddress(base.getText());
        }
        String type = emitExpressionType(base);
        String index = emitValue(ctx.expression(1));
        String result = "%v" + tempCount++;
        emit(result + " = getelementptr " + type + ", ptr " + address + ", i32 0, i32 " + index);
        return result;
    }
    private String emitAddress(String name) {
        for (Map<String, String> scope : scopes){
            if (scope.get(name)!=null){
                return scope.get(name);
            }
        }
            if (globalTable.containsKey(name)) {
                return "@" + name;
            }
        return null;
    }

    private String emitLogicalAnd(Splc.ExpressionContext ctx) {

        String condition = emitValue(ctx.expression(0));
        String cond = "%v" + tempCount++;
        emit(cond + " = icmp ne i32 " + condition + ", 0");

        String rhsLabel = newLabel("and_rhs");
        String falseLabel = newLabel("and_false");
        String endLabel = newLabel("and_end");

        emit("br i1 "+cond+", label %"+rhsLabel+", label %"+falseLabel);
        currentBlockTerminated = true;

        emitLabel(falseLabel);
        emit("br label %" + endLabel);
        currentBlockTerminated = true;

        emitLabel(rhsLabel);

        String rhsPredecessor = rhsLabel;
        String right = emitValue(ctx.expression(1));
        rhsPredecessor = currentLabel;
        String result1 = "%v" + tempCount++;
        emit(result1+" = icmp ne i32 " + right + ", 0");
        String result2 = "%v" + tempCount++;
        emit(result2+" = zext i1 " + result1 + " to i32");

        if (!currentBlockTerminated) {
            emit("br label %" + endLabel);
            currentBlockTerminated = true;
        }

        emitLabel(endLabel);
        String result = "%v" + tempCount++;
        emit(result+" = phi i32 [ 0,%"+falseLabel+" ]"+","+"[ "+result2+",%" + rhsPredecessor + " ]");
        return result;
    }

    private String emitLogicalOr(Splc.ExpressionContext ctx) {

        String condition = emitValue(ctx.expression(0));
        String cond = "%v" + tempCount++;
        emit(cond + " = icmp ne i32 " + condition + ", 0");

        String rhsLabel = newLabel("or_rhs");
        String trueLabel = newLabel("or_true");
        String endLabel = newLabel("or_end");

        emit("br i1 "+cond+", label %"+trueLabel+", label %"+rhsLabel);
        currentBlockTerminated = true;

        emitLabel(trueLabel);
        emit("br label %" + endLabel);
        currentBlockTerminated = true;

        emitLabel(rhsLabel);
        String rhsPredecessor = rhsLabel;
        String right = emitValue(ctx.expression(1));
        rhsPredecessor = currentLabel;
        String result1 = "%v" + tempCount++;
        emit(result1+" = icmp ne i32 " + right + ", 0");
        String result2 = "%v" + tempCount++;
        emit(result2+" = zext i1 " + result1 + " to i32");

        if (!currentBlockTerminated) {
            emit("br label %" + endLabel);
            currentBlockTerminated = true;
        }

        emitLabel((endLabel));
        String result = "%v" + tempCount++;
        emit(result+" = phi i32 [ 1,%"+trueLabel+" ]"+","+"[ "+result2+",%"+rhsPredecessor+" ]");
        return result;
    }

    private String emitFunctionCall(Splc.ExpressionContext ctx) {
        String functionName = ctx.Identifier().getText();

        if (functionName.equals("read")) {
            String result = "%v" + tempCount++;
            emit(result + " = call i32 @read()");
            blockValues.clear();
            return result;
        }

        if (functionName.equals("write")) {
            String value = emitValue(ctx.argumentList().expression(0));

            String result = "%v" + tempCount++;
            emit(result + " = call i32 @write(i32 " + value + ")");
            blockValues.clear();
            return result;
        }

        Splc.FunctionDefContext function = functionTable.get(functionName);
        List<String> args = new ArrayList<>();
        if (ctx.argumentList() != null) {
            int argCount = 0;
            for (Splc.ExpressionContext arg : ctx.argumentList().expression()) {
                Splc.VariableDeclContext paramVar = function.parameterList().parameter(argCount).variableDecl();
                if (paramVar.arrayDimension().size() > 0) {
                    String address = emitArrayArgumentAddress(arg);
                    args.add("ptr " + address);
                } else {
                    String type = emitType(paramVar);
                    String value = emitValue(arg);
                    args.add(type + " " + value);
                }
                argCount++;
            }
        }
        String result = "%v" + tempCount++;
        String argString = "";
        for (int i = 0; i < args.size(); i++) {
            if (i > 0) {
                argString += ", ";
            }
            argString += args.get(i);
        }
        emit(result + " = call i32 @" + functionName + "(" + argString + ")");
        blockValues.clear();
        return result;
    }

    private String emitParameterList(Splc.FunctionDefContext ctx) {
        List<String> args = new ArrayList<>();
        if (ctx.parameterList() != null) {
            int argCount = 0;
            for (Splc.ParameterContext param : ctx.parameterList().parameter()) {
                Splc.VariableDeclContext var = param.variableDecl();
                String type;
                if (var.arrayDimension().size() > 0) {
                    type = "ptr";
                } else {
                    type = emitType(var);
                }
                args.add(type + " %arg" + argCount);
                argCount+=1;
            }
        }
        String argString = "";
        for (int i = 0; i < args.size(); i++) {
            if (i > 0) {
                argString += ", ";
            }
            argString += args.get(i);
        }

        return argString;
    }

    private String emitType(Splc.VariableDeclContext ctx) {
        String type;
        if (ctx.type().INT() != null) {
            type = "i32";
        } else {
            String structName = ctx.type().Identifier().getText();
            type = "%struct." + structName;
        }
        for (int i = ctx.arrayDimension().size() - 1; i >= 0; i--) {
                String dimension = ctx.arrayDimension(i).Number().getText();
                type = "[" + dimension + " x " + type + "]";
            }
            return type;
        }

    private int emitFieldIndex(String structName, String fieldName) {
        Splc.StructDefContext struct = structTable.get(structName);
        int index = 0;
        for (Splc.FieldDefContext field : struct.fieldDef()) {
            Splc.VariableDeclContext var = field.variableDecl();
            String name = var.Identifier().getText();
            if (name.equals(fieldName)){
                return index;
            }
            index++;
        }
        return -1;
    }

    private String emitFieldType(String structName, String fieldName) {
        Splc.StructDefContext struct = structTable.get(structName);

        for (Splc.FieldDefContext field : struct.fieldDef()) {
            Splc.VariableDeclContext var = field.variableDecl();
            String name = var.Identifier().getText();
            if (name.equals(fieldName)) {
                return emitType(var);
            }
        }
        return null;
    }
    private String emitStructAddress(Splc.ExpressionContext ctx) {
        Splc.ExpressionContext base = ctx.expression(0);
        String address;
        if (base.DOT() != null) {
            address = emitStructAddress(base);
        }
        else if (base.LBRACK() != null) {
            address = emitAddress(base);
        }
        else {
            address = emitAddress(base.getText());
        }
        String structType = emitExpressionType(base);
        String structName = structType.replace("%struct.", "");
        String fieldName = ctx.Identifier().getText();
        int index = emitFieldIndex(structName, fieldName);
        String result = "%v" + tempCount++;
        emit(result + " = getelementptr " + structType + ", ptr " + address + ", i32 0, i32 "+index);
        return result;
    }
    private String emitArrayArgumentAddress(
        Splc.ExpressionContext arg) {
        if (arg.LBRACK() != null) {
            return emitAddress(arg);
        }

        if (arg.DOT() != null) {
            return emitStructAddress(arg);
        }

        if (arg.LPAREN() != null) {
            return emitArrayArgumentAddress(arg.expression(0));
        }

        return emitAddress(arg.getText());
    }

    private String emitValue(Splc.ExpressionContext ctx) {
        Integer folded = tryFoldConstant(ctx);
        if (folded != null) {
            return Integer.toString(folded);
        }
        if (ctx.Identifier() != null && ctx.LPAREN() != null) {
            return emitFunctionCall(ctx);
        }
        if (ctx.DOT() != null) {
            String structType = emitExpressionType(ctx.expression(0));
            String address = emitStructAddress(ctx);
            String structName = structType.replace("%struct.", "");
            String fieldName = ctx.Identifier().getText();
            String type = emitFieldType(structName, fieldName);
            String result = "%v" + tempCount++;
            emit(result + " = load " + type + ", ptr " + address);
            return result;
        }
        if (ctx.ASSIGN() != null) {
            Splc.ExpressionContext left = ctx.expression(0);
            if (left.DOT() != null) {
                String structType = emitExpressionType(left.expression(0));
                String address = emitStructAddress(left);
                String structName = structType.replace("%struct.", "");
                String fieldName = left.Identifier().getText();
                String type = emitFieldType(structName, fieldName);
                String value = emitValue(ctx.expression(1));
                emit("store "+ type + " " + value + ", ptr " + address);
                return value;
            }
            if(ctx.expression(0).LBRACK() == null){
                String name = ctx.expression(0).getText();
                String address = emitAddress(name);
                String value = emitValue(ctx.expression(1));
                String type = emitType(name);
                emit("store " + type + " "+ value + ", ptr "+ address);
                if ("i32".equals(type)) blockValues.put(address, value);
                return value;
            }
            if(ctx.expression(0).LBRACK() != null){
                String type = emitExpressionType(ctx.expression(0));
                String address = emitAddress(ctx.expression(0));
                String value = emitValue(ctx.expression(1));
                emit("store " + type + " " + value + ", ptr " + address);
                return value;
            }
        }
        if (ctx.LPAREN() != null) {
            return emitValue(ctx.expression(0));
        }
        if (ctx.AND() != null) {
            return emitLogicalAnd(ctx);
        }

        if (ctx.OR() != null) {
            return emitLogicalOr(ctx);
        }
        if (ctx.PLUS() != null && ctx.expression().size() == 1) {
            String value = emitValue(ctx.expression(0));
            return value;
        }
        if (ctx.PLUS() != null) {
            String value1 = emitValue(ctx.expression(0));
            String value2 = emitValue(ctx.expression(1));
            String result = "%v" + tempCount++;
            emit(result+" = add i32 "+ value1 + ", "+value2);
            return result;
        }
        if (ctx.MINUS() != null && ctx.expression().size() == 2) {
            String value1 = emitValue(ctx.expression(0));
            String value2 = emitValue(ctx.expression(1));
            String result = "%v" + tempCount++;
            emit(result+" = sub i32 "+ value1 + ", "+value2);
            return result;
        }
        if (ctx.MUL() != null) {
            String value1 = emitValue(ctx.expression(0));
            String value2 = emitValue(ctx.expression(1));
            String result = "%v" + tempCount++;
            emit(result+" = mul i32 "+ value1 + ", "+value2);
            return result;
        }
        if (ctx.DIV() != null) {
            String value1 = emitValue(ctx.expression(0));
            String value2 = emitValue(ctx.expression(1));
            String result = "%v" + tempCount++;
            emit(result+" = sdiv i32 "+ value1 + ", "+value2);
            return result;
        }
        if (ctx.MOD() != null) {
            String value1 = emitValue(ctx.expression(0));
            String value2 = emitValue(ctx.expression(1));
            String result = "%v" + tempCount++;
            emit(result+" = srem i32 "+ value1 + ", "+value2);
            return result;
        }
        if (ctx.POW() != null) {
            String value1 = emitValue(ctx.expression(0));
            String value2 = emitValue(ctx.expression(1));
            String result = "%v" + tempCount++;
            emit(result + " = call i32 @__spl_pow(i32 " +value1+", i32 "+ value2 + ")");
            return result;
        }

        if (ctx.MINUS() != null && ctx.expression().size() == 1) {
            String value = emitValue(ctx.expression(0));
            String result = "%v" + tempCount++;
            emit(result+" = sub i32 0, "+value);
            return result;
        }
        if (ctx.NOT() != null) {
            String value = emitValue(ctx.expression(0));
            String result1 = "%v" + tempCount++;
            emit(result1+" = icmp eq i32 " + value + ", 0");
            String result2 = "%v" + tempCount++;
            emit(result2+" = zext i1 " + result1 + " to i32");
            return result2;
        }
        if (ctx.LT() != null) {
            String value1 = emitValue(ctx.expression(0));
            String value2 = emitValue(ctx.expression(1));
            String result1 = "%v" + tempCount++;
            emit(result1+" = icmp slt i32 " + value1 + ", " + value2);
            String result2 = "%v" + tempCount++;
            emit(result2+" = zext i1 " + result1 + " to i32");
            return result2;
        }
        if (ctx.LE() != null) {
            String value1 = emitValue(ctx.expression(0));
            String value2 = emitValue(ctx.expression(1));
            String result1 = "%v" + tempCount++;
            emit(result1+" = icmp sle i32 " + value1 + ", " + value2);
            String result2 = "%v" + tempCount++;
            emit(result2+" = zext i1 " + result1 + " to i32");
            return result2;
        }
        if (ctx.GT() != null) {
            String value1 = emitValue(ctx.expression(0));
            String value2 = emitValue(ctx.expression(1));
            String result1 = "%v" + tempCount++;
            emit(result1+" = icmp sgt i32 " + value1 + ", " + value2);
            String result2 = "%v" + tempCount++;
            emit(result2+" = zext i1 " + result1 + " to i32");
            return result2;
        }
        if (ctx.GE() != null) {
            String value1 = emitValue(ctx.expression(0));
            String value2 = emitValue(ctx.expression(1));
            String result1 = "%v" + tempCount++;
            emit(result1+" = icmp sge i32 " + value1 + ", " + value2);
            String result2 = "%v" + tempCount++;
            emit(result2+" = zext i1 " + result1 + " to i32");
            return result2;
        }
        if (ctx.EQ() != null) {
            String value1 = emitValue(ctx.expression(0));
            String value2 = emitValue(ctx.expression(1));
            String result1 = "%v" + tempCount++;
            emit(result1+" = icmp eq i32 " + value1 + ", " + value2);
            String result2 = "%v" + tempCount++;
            emit(result2+" = zext i1 " + result1 + " to i32");
            return result2;
        }
        if (ctx.NEQ() != null) {
            String value1 = emitValue(ctx.expression(0));
            String value2 = emitValue(ctx.expression(1));
            String result1 = "%v" + tempCount++;
            emit(result1+" = icmp ne i32 " + value1 + ", " + value2);
            String result2 = "%v" + tempCount++;
            emit(result2+" = zext i1 " + result1 + " to i32");
            return result2;
        }
        if(ctx.Number()!=null){
            return ctx.Number().getText();
        }
        else if(ctx.Identifier() != null && ctx.LPAREN() == null){
            String name = ctx.Identifier().getText();
            String address = emitAddress(name);
            String type = emitType(name);
            if ("i32".equals(type)) {
                String cached = blockValues.get(address);
                if (cached != null) return cached;
            }
            String result = "%v" + tempCount++;
            emit(result + " = load " + type + ", ptr " + address);
            if ("i32".equals(type)) blockValues.put(address, result);
            return result;
        }
        if (ctx.LBRACK() != null) {
            String address = emitAddress(ctx);
            String type = emitExpressionType(ctx);
            String result = "%v" + tempCount++;
            emit(result + " = load " + type + ", ptr " + address);
            return result;
        }
        return null;
    }

    /**
     * Fold only side-effect-free integer expressions whose value is known at
     * compile time. Java int arithmetic has the same 32-bit wrapping behavior
     * as the emitted LLVM add/sub/mul instructions (which carry no nsw flag).
     * Division, remainder, and exponentiation are intentionally left untouched.
     */
    private Integer tryFoldConstant(Splc.ExpressionContext ctx) {
        if (ctx.Number() != null) {
            try {
                return Integer.parseInt(ctx.Number().getText());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }

        if (ctx.LPAREN() != null && ctx.Identifier() == null) {
            return tryFoldConstant(ctx.expression(0));
        }

        int childCount = ctx.expression().size();
        if (childCount == 1) {
            Integer value = tryFoldConstant(ctx.expression(0));
            if (value == null) return null;
            if (ctx.PLUS() != null) return value;
            if (ctx.MINUS() != null) return -value;
            if (ctx.NOT() != null) return value == 0 ? 1 : 0;
            return null;
        }

        if (childCount != 2) return null;
        Integer left = tryFoldConstant(ctx.expression(0));
        Integer right = tryFoldConstant(ctx.expression(1));
        if (left == null || right == null) return null;

        if (ctx.PLUS() != null) return left + right;
        if (ctx.MINUS() != null) return left - right;
        if (ctx.MUL() != null) return left * right;
        if (ctx.LT() != null) return left < right ? 1 : 0;
        if (ctx.LE() != null) return left <= right ? 1 : 0;
        if (ctx.GT() != null) return left > right ? 1 : 0;
        if (ctx.GE() != null) return left >= right ? 1 : 0;
        if (ctx.EQ() != null) return left.intValue() == right.intValue() ? 1 : 0;
        if (ctx.NEQ() != null) return left.intValue() != right.intValue() ? 1 : 0;
        if (ctx.AND() != null) return left != 0 && right != 0 ? 1 : 0;
        if (ctx.OR() != null) return left != 0 || right != 0 ? 1 : 0;
        return null;
    }

    protected void emit(String line) { ir.append(line).append('\n'); }
    /** The ONLY required interface for the fixed framework. */
    public String generate(Splc.ProgramContext tree) {
        ir.setLength(0);
        visit(tree);
        return ir.toString();
    }
    @Override public Void visitProgram(Splc.ProgramContext ctx) {

        // TODO: register symbols and types; translate global declarations, then functions.
        for (Splc.GlobalDefContext def : ctx.globalDef()) {
            if (def.structDef() != null) {
                Splc.StructDefContext struct = def.structDef();
                String name = struct.Identifier().getText();
                structTable.put(name, struct);
            } else if (def.globalVarDef() != null) {
                Splc.GlobalVarDefContext globalVar = def.globalVarDef();
                Splc.VariableDeclContext var = globalVar.variableDecl();
                String name = var.Identifier().getText();
                globalTable.put(name, var);
            } else if (def.functionDef() != null) {
                Splc.FunctionDefContext func = def.functionDef();
                String name = func.Identifier().getText();
                functionTable.put(name, func);
            }
        }
        emit("declare i32 @read()");
        emit("declare i32 @write(i32)");
        emit("declare i32 @__spl_pow(i32, i32)");

        for (Splc.GlobalDefContext def : ctx.globalDef()) {
            if (def.structDef() != null) {
                visit(def.structDef());
            } else if (def.globalVarDef() != null) {
                visit(def.globalVarDef());
            } else if (def.functionDef() != null) {
                visit(def.functionDef());
            }
        }
        return null;
    }
    private boolean functionBody = false;
    @Override public Void visitFunctionDef(Splc.FunctionDefContext ctx) {
        String name = ctx.Identifier().getText();
        String argString = emitParameterList(ctx);
        if (ctx.type().INT() != null) {
            currentReturnType = "i32";
        } else {
            currentReturnType = "%struct." + ctx.type().Identifier().getText();
        }
        emit("define " + currentReturnType + " @" + name + "(" + argString + ") {");
        emitLabel("entry");
        scopes.push(new LinkedHashMap<>());
        typeScopes.push(new LinkedHashMap<>());
        if (ctx.parameterList() != null) {
            int argCount = 0;
            for (Splc.ParameterContext para : ctx.parameterList().parameter()) {
                String paramName = para.variableDecl().Identifier().getText();
                String type = emitType(para.variableDecl());
                if (para.variableDecl().arrayDimension().size() > 0) {
                    scopes.peek().put(paramName, "%arg" + argCount);
                    typeScopes.peek().put(paramName, type);

                }else{
                    String address = "%v" + tempCount++;
                    emit(address + " = alloca " + type);
                    scopes.peek().put(paramName, address);
                    typeScopes.peek().put(paramName, type);
                    emit("store " + type + " %arg" + argCount + ", ptr " + address);
                    if ("i32".equals(type)) blockValues.put(address, "%arg" + argCount);
                }
                argCount++;
            }
        }
        functionBody = true;
        visit(ctx.block());
        emit("}");
        return null;
    }

    @Override public Void visitBlock(Splc.BlockContext ctx) {
        if (!functionBody) {
            scopes.push(new LinkedHashMap<>());
            typeScopes.push(new LinkedHashMap<>());
        }
        functionBody = false;
        for (Splc.StatementContext stmt : ctx.statement()) {
            if (currentBlockTerminated==true){
                break;
            }
            visit(stmt);
        }
        scopes.pop();
        typeScopes.pop();
        return null;
    }
    @Override public Void visitReturnStatement(Splc.ReturnStatementContext ctx) {
        String value = emitValue(ctx.expression());
        emit("ret " + currentReturnType + " " + value);
        currentBlockTerminated = true;
        return null;
    }

    @Override public Void visitLocalVarDef(Splc.LocalVarDefContext ctx) {
        Splc.VariableDeclContext var = ctx.variableDecl();
        String name = var.Identifier().getText();
        String type = emitType(ctx.variableDecl());
        String address = "%v" + tempCount++;
        emit(address + " = alloca " + type);
        scopes.peek().put(name, address);
        typeScopes.peek().put(name, type);
        if (ctx.expression() != null) {
            String value = emitValue(ctx.expression());
            emit("store " + type + " " + value + ", ptr " + address);
            if ("i32".equals(type)) blockValues.put(address, value);
        }
        return null;
    }
    @Override public Void visitGlobalVarDef(Splc.GlobalVarDefContext ctx) {
        Splc.VariableDeclContext var = ctx.variableDecl();
        String name = var.Identifier().getText();
        String type = emitType(ctx.variableDecl());
        String value = "0";
        if (!type.equals("i32")) {
            value = "zeroinitializer";
        }
        emit("@" + name + " = global " + type + " " + value);
        return null;
    }

    @Override public Void visitExpressionStatement(Splc.ExpressionStatementContext ctx) {
        emitValue(ctx.expression());
        return null;
    }

    @Override public Void visitIfStatement(Splc.IfStatementContext ctx) {
        String condition = emitValue(ctx.expression());
        String cond = "%v" + tempCount++;
        emit(cond + " = icmp ne i32 " + condition + ", 0");
        String trueLabel = newLabel("if_true");
        String falseLabel = newLabel("if_false");
        String endLabel = newLabel("if_end");
        emit("br i1 "+cond+", label %"+trueLabel+", label %"+falseLabel);
        currentBlockTerminated = true;
        emitLabel(trueLabel);
        visit(ctx.block(0));
        if (!currentBlockTerminated) {
            emit("br label %" + endLabel);
            currentBlockTerminated = true;
        }
        if (ctx.ELSE() != null) {
            emitLabel(falseLabel);
            currentBlockTerminated = false;
            visit(ctx.block(1));
            if (!currentBlockTerminated) {
                emit("br label %" + endLabel);
                currentBlockTerminated = true;
            }
        } else {
                emitLabel(falseLabel);
                currentBlockTerminated = false;
                
                emit("br label %" + endLabel);
                currentBlockTerminated = true;
        }
        emitLabel(endLabel);
        currentBlockTerminated = false;
        return null;
    }

    @Override public Void visitWhileStatement(Splc.WhileStatementContext ctx) {
        String condLabel = newLabel("while_cond");
        String bodyLabel = newLabel("while_body");
        String endLabel = newLabel("while_end");

        emit("br label %" + condLabel);
        currentBlockTerminated = true;
        emitLabel(condLabel);
        String condition = emitValue(ctx.expression());
        String cond = "%v" + tempCount++;
        emit(cond + " = icmp ne i32 " + condition + ", 0");
        emit("br i1 "+cond+", label %"+bodyLabel+", label %"+endLabel);
        currentBlockTerminated = true;
        emitLabel(bodyLabel);
        visit(ctx.block());

        if (!currentBlockTerminated) {
            emit("br label %" + condLabel);
            currentBlockTerminated = true;
        }

        emitLabel(endLabel);
        return null;
    }

    @Override public Void visitStructDef(Splc.StructDefContext ctx) {
        String structName = ctx.Identifier().getText();
        List<String> fields = new ArrayList<>();
        for (Splc.FieldDefContext field : ctx.fieldDef()) {
            Splc.VariableDeclContext var = field.variableDecl();
            String type = emitType(var);
            fields.add(type);
        }
        String types = "";
        for (int i = 0; i < fields.size(); i++) {
            if (i > 0) {
                types += ", ";
            }
            types += fields.get(i);
        }
        emit("%struct."+structName+" = type { " + types + " }");
        return null;
    }
    
}
