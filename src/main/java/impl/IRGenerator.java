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
    // Only global integers need a memory cache. Invalidate at calls and CFG edges.
    private final Map<String, String> blockValues = new LinkedHashMap<>();
    // In a proven unit-stride loop each unrolled copy uses base + offset.
    // The wide guard proves these indices do not wrap at the signed i32 limit.
    private record Lane(String base, int offset, boolean nonnegative) {}
    private final Map<String, Lane> lanes = new LinkedHashMap<>();
    private record ArrayBase(String type, String pointer, String index) {}
    private final Map<ArrayBase, String> firstElements = new LinkedHashMap<>();
    private record ModKey(String index, int divisor) {}
    private final Map<ModKey, String> firstRemainders = new LinkedHashMap<>();
    //用来追踪模块是否结束，防止return后继续生成代码
    private boolean currentBlockTerminated = false;
    private String currentLabel;
    private String currentReturnType;
    private void emitLabel(String label) {
        emit(label + ":");
        currentLabel = label;
        currentBlockTerminated = false;
        blockValues.clear();
        firstElements.clear();
        firstRemainders.clear();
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
        Lane lane = lanes.get(index);
        if (lane == null) {
            return instruction("getelementptr " + type + ", ptr " + address + ", i32 0, i32 " + index);
        }
        // Reuse only address arithmetic. An intervening store may change the element.
        ArrayBase key = new ArrayBase(type, address, lane.base());
        String first = firstElements.computeIfAbsent(key, k ->
                instruction("getelementptr " + k.type() + ", ptr " + k.pointer() + ", i32 0, i32 " + k.index()));
        if (lane.offset() == 0) return first;
        return instruction("getelementptr " + emitElementType(type) + ", ptr " + first
                + ", i32 " + lane.offset());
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

    // Every local i32 gets a unique binding ID in scopes. Its address cannot
    // escape in SPL. Arrays, structs and globals keep their real addresses.
    private final Map<String, String> locals = new LinkedHashMap<>();

    private record Edge(String label, Map<String, String> values) {}

    private Edge edge() {
        return new Edge(currentLabel, new LinkedHashMap<>(locals));
    }

    private void restore(Edge from) {
        locals.clear();
        locals.putAll(from.values());
    }

    private String instruction(String rhs) {
        String result = "%v" + tempCount++;
        emit(result + " = " + rhs);
        return result;
    }

    private String phi(String a, String labelA, String b, String labelB) {
        if (a.equals(b)) return a;
        return instruction("phi i32 [ " + a + ", %" + labelA + " ], [ " + b + ", %" + labelB + " ]");
    }

    // A return does not contribute an incoming edge at a join.
    private void join(String label, Edge a, Edge b) {
        if (a == null && b == null) return;
        emitLabel(label);
        if (a == null || b == null) {
            restore(a == null ? b : a);
            return;
        }
        restore(a);
        locals.replaceAll((id, value) -> phi(value, a.label(), b.values().get(id), b.label()));
    }

    private Edge jump(String target) {
        if (currentBlockTerminated) return null;
        emit("br label %" + target);
        currentBlockTerminated = true;
        return edge();
    }

    private String emitLogical(Splc.ExpressionContext ctx) {
        boolean and = ctx.AND() != null;
        String cond = emitCondition(ctx.expression(0));
        String rhs = newLabel("logic_rhs");
        String end = newLabel("logic_end");
        Edge left = edge();
        emit("br i1 " + cond + ", label %" + (and ? rhs : end) + ", label %" + (and ? end : rhs));
        emitLabel(rhs);
        String value = instruction("zext i1 " + emitCondition(ctx.expression(1)) + " to i32");
        Edge right = jump(end);
        join(end, left, right);
        return phi(and ? "0" : "1", left.label(), value, right.label());
    }

    private String predicate(Splc.ExpressionContext ctx) {
        if (ctx.LT() != null) return "slt";
        if (ctx.LE() != null) return "sle";
        if (ctx.GT() != null) return "sgt";
        if (ctx.GE() != null) return "sge";
        if (ctx.EQ() != null) return "eq";
        if (ctx.NEQ() != null) return "ne";
        return null;
    }

    private String emitCondition(Splc.ExpressionContext ctx) {
        if (ctx.LPAREN() != null && ctx.Identifier() == null) return emitCondition(ctx.expression(0));
        String pred = predicate(ctx);
        if (pred == null) return instruction("icmp ne i32 " + emitValue(ctx) + ", 0");
        Splc.ExpressionContext left = ctx.expression(0);
        // Divisibility by 2^k depends only on the low k bits, even for negative inputs.
        if ((pred.equals("eq") || pred.equals("ne")) && left.MOD() != null
                && Integer.valueOf(0).equals(tryFoldConstant(ctx.expression(1)))) {
            Integer d = tryFoldConstant(left.expression(1));
            if (d != null && d > 0 && Integer.bitCount(d) == 1) {
                String low = instruction("and i32 " + emitValue(left.expression(0)) + ", " + (d - 1));
                return instruction("icmp " + pred + " i32 " + low + ", 0");
            }
        }
        String a = emitValue(left);
        String b = emitValue(ctx.expression(1));
        return instruction("icmp " + pred + " i32 " + a + ", " + b);
    }

    // For d > 1 not a power of two, choose k = 32 + floor(log2 d).
    // Multiplication by ceil(2^k/d) overestimates |x|/d by less than 1/d,
    // so it cannot cross the next integer. For x < 0 correct the arithmetic
    // shift's floor to truncation toward zero (the reciprocal is strictly high).
    private String emitDivision(String x, String divisor, boolean remainder) {
        if (divisor.startsWith("%") || divisor.equals("undef")) {
            return instruction((remainder ? "srem" : "sdiv") + " i32 " + x + ", " + divisor);
        }
        int d;
        try {
            d = Integer.parseInt(divisor);
        } catch (NumberFormatException ignored) {
            d = 0;
        }
        if (d <= 0) return instruction((remainder ? "srem" : "sdiv") + " i32 " + x + ", " + divisor);
        if (d == 1) return remainder ? "0" : x;
        Lane lane = lanes.get(x);
        if (remainder && lane != null && lane.nonnegative() && Integer.bitCount(d) != 1) {
            ModKey key = new ModKey(lane.base(), d);
            String first = firstRemainders.computeIfAbsent(key,
                    k -> constantDivision(k.index(), k.divisor(), true, true));
            int offset = lane.offset() % d;
            if (offset == 0) return first;
            // 0 <= first + offset < 2*d and first + offset <= base + lane.offset.
            String sum = instruction("add i32 " + first + ", " + offset);
            String wrap = instruction("icmp uge i32 " + sum + ", " + d);
            String reduced = instruction("sub i32 " + sum + ", " + d);
            return instruction("select i1 " + wrap + ", i32 " + reduced + ", i32 " + sum);
        }
        return constantDivision(x, d, remainder, lane != null && lane.nonnegative());
    }

    private String constantDivision(String x, int d, boolean remainder, boolean nonnegative) {
        String q;
        if (Integer.bitCount(d) == 1) {
            int bits = Integer.numberOfTrailingZeros(d);
            if (nonnegative) {
                return remainder ? instruction("and i32 " + x + ", " + (d - 1))
                        : instruction("lshr i32 " + x + ", " + bits);
            }
            String sign = instruction("ashr i32 " + x + ", 31");
            String bias = instruction("and i32 " + sign + ", " + (d - 1));
            String biased = instruction("add i32 " + x + ", " + bias);
            q = instruction("ashr i32 " + biased + ", " + bits);
        } else {
            int shift = 63 - Integer.numberOfLeadingZeros(d);
            long multiplier = ((1L << shift) + d - 1) / d;
            String wide = instruction("sext i32 " + x + " to i64");
            String product = instruction("mul i64 " + wide + ", " + multiplier);
            String high = instruction("ashr i64 " + product + ", " + shift);
            String truncated = instruction("trunc i64 " + high + " to i32");
            q = truncated;
            if (!nonnegative) {
                String correction = instruction("lshr i32 " + x + ", 31");
                q = instruction("add i32 " + truncated + ", " + correction);
            }
        }
        if (!remainder) return q;
        String multiple = instruction("mul i32 " + q + ", " + d);
        return instruction("sub i32 " + x + ", " + multiple);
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
            while (left.LPAREN() != null && left.Identifier() == null) left = left.expression(0);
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
            if (left.LBRACK() == null) {
                String name = left.getText();
                String address = emitAddress(name);
                String value = emitValue(ctx.expression(1));
                if (locals.containsKey(address)) {
                    locals.put(address, value);
                    return value;
                }
                String type = emitType(name);
                emit("store " + type + " "+ value + ", ptr "+ address);
                if ("i32".equals(type)) blockValues.put(address, value);
                return value;
            }
            if (left.LBRACK() != null) {
                String type = emitExpressionType(left);
                String address = emitAddress(left);
                String value = emitValue(ctx.expression(1));
                emit("store " + type + " " + value + ", ptr " + address);
                return value;
            }
        }
        if (ctx.LPAREN() != null) {
            return emitValue(ctx.expression(0));
        }
        if (ctx.AND() != null || ctx.OR() != null) return emitLogical(ctx);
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
        if (ctx.DIV() != null || ctx.MOD() != null) {
            String x = emitValue(ctx.expression(0));
            String d = emitValue(ctx.expression(1));
            return emitDivision(x, d, ctx.MOD() != null);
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
        if (predicate(ctx) != null) {
            return instruction("zext i1 " + emitCondition(ctx) + " to i32");
        }
        if(ctx.Number()!=null){
            return ctx.Number().getText();
        }
        else if(ctx.Identifier() != null && ctx.LPAREN() == null){
            String name = ctx.Identifier().getText();
            String address = emitAddress(name);
            if (locals.containsKey(address)) return locals.get(address);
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
    private RecursiveCache recursiveCache;
    @Override public Void visitFunctionDef(Splc.FunctionDefContext ctx) {
        String name = ctx.Identifier().getText();
        String argString = emitParameterList(ctx);
        if (ctx.type().INT() != null) {
            currentReturnType = "i32";
        } else {
            currentReturnType = "%struct." + ctx.type().Identifier().getText();
        }
        recursiveCache = RecursiveCache.analyze(ctx);
        if (recursiveCache != null) recursiveCache.declare(this::emit);
        emit("define " + currentReturnType + " @" + name + "(" + argString + ") {");
        locals.clear();
        emitLabel("entry");
        if (recursiveCache != null) {
            recursiveCache.lookup(this::emit);
            emitLabel("memo.miss");
        }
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

                } else if ("i32".equals(type)) {
                    String id = "%arg" + argCount;
                    scopes.peek().put(paramName, id);
                    typeScopes.peek().put(paramName, type);
                    locals.put(id, id);
                } else {
                    String address = "%v" + tempCount++;
                    emit(address + " = alloca " + type);
                    scopes.peek().put(paramName, address);
                    typeScopes.peek().put(paramName, type);
                    emit("store " + type + " %arg" + argCount + ", ptr " + address);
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
        emitBlock(ctx.statement());
        return null;
    }

    private void emitBlock(List<Splc.StatementContext> statements) {
        if (!functionBody) {
            scopes.push(new LinkedHashMap<>());
            typeScopes.push(new LinkedHashMap<>());
        }
        functionBody = false;
        for (Splc.StatementContext stmt : statements) {
            if (currentBlockTerminated==true){
                break;
            }
            visit(stmt);
        }
        for (String id : scopes.pop().values()) locals.remove(id);
        typeScopes.pop();
    }
    @Override public Void visitReturnStatement(Splc.ReturnStatementContext ctx) {
        String value = emitValue(ctx.expression());
        if (recursiveCache != null) recursiveCache.remember(this::emit, value);
        emit("ret " + currentReturnType + " " + value);
        currentBlockTerminated = true;
        return null;
    }

    @Override public Void visitLocalVarDef(Splc.LocalVarDefContext ctx) {
        Splc.VariableDeclContext var = ctx.variableDecl();
        String name = var.Identifier().getText();
        String type = emitType(ctx.variableDecl());
        String address = "%v" + tempCount++;
        scopes.peek().put(name, address);
        typeScopes.peek().put(name, type);
        if ("i32".equals(type)) {
            locals.put(address, "undef");
            if (ctx.expression() != null) locals.put(address, emitValue(ctx.expression()));
            return null;
        }
        emit(address + " = alloca " + type);
        if (ctx.expression() != null) {
            String value = emitValue(ctx.expression());
            emit("store " + type + " " + value + ", ptr " + address);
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

    // If both arms only add a known delta to the same local, select the
    // delta. No calls, loads or assignments are speculated.
    private record Update(String name, int step) {}

    private Update update(Splc.StatementContext stmt) {
        if (stmt.expressionStatement() == null) return null;
        var set = stmt.expressionStatement().expression();
        if (set.ASSIGN() == null || !simpleName(set.expression(0))) return null;
        String name = set.expression(0).getText();
        var rhs = set.expression(1);
        if (rhs.expression().size() != 2 || (rhs.PLUS() == null && rhs.MINUS() == null)
                || !simpleName(rhs.expression(0)) || !name.equals(rhs.expression(0).getText())) return null;
        Integer delta = tryFoldConstant(rhs.expression(1));
        return delta == null ? null : new Update(name, rhs.MINUS() == null ? delta : -delta);
    }

    private boolean simpleName(Splc.ExpressionContext e) {
        return e.Identifier() != null && e.getChildCount() == 1;
    }

    private boolean selectUpdate(Splc.IfStatementContext ctx, String condition) {
        if (ctx.block(0).statement().size() != 1) return false;
        Update yes = update(ctx.block(0).statement(0));
        if (yes == null) return false;
        String id = emitAddress(yes.name());
        if (!locals.containsKey(id)) return false;
        int other = 0;
        if (ctx.ELSE() != null) {
            if (ctx.block(1).statement().size() != 1) return false;
            Update no = update(ctx.block(1).statement(0));
            if (no == null || !yes.name().equals(no.name())) return false;
            other = no.step();
        }
        String step = instruction("select i1 " + condition + ", i32 " + yes.step() + ", i32 " + other);
        locals.put(id, instruction("add i32 " + locals.get(id) + ", " + step));
        return true;
    }

    @Override public Void visitIfStatement(Splc.IfStatementContext ctx) {
        String cond = emitCondition(ctx.expression());
        if (selectUpdate(ctx, cond)) return null;
        String yes = newLabel("if_true");
        String end = newLabel("if_end");
        String no = ctx.ELSE() == null ? end : newLabel("if_false");
        Edge before = edge();
        emit("br i1 " + cond + ", label %" + yes + ", label %" + no);
        emitLabel(yes);
        visit(ctx.block(0));
        Edge taken = jump(end);
        Edge skipped = before;
        if (ctx.ELSE() != null) {
            restore(before);
            emitLabel(no);
            visit(ctx.block(1));
            skipped = jump(end);
        }
        join(end, taken, skipped);
        return null;
    }

    private int unrollFactor(Splc.WhileStatementContext ctx, LoopFacts facts) {
        var test = ctx.expression();
        var body = ctx.block().statement();
        if (test.LT() == null || !simpleName(test.expression(0)) || body.isEmpty()
                || facts.complex || facts.cost > 48) return 1;
        Update last = update(body.get(body.size() - 1));
        if (last == null || last.step() != 1 || !last.name().equals(test.expression(0).getText())
                || !locals.containsKey(emitAddress(last.name()))
                || facts.writes.getOrDefault(last.name(), 0) != 1
                || facts.declared.contains(last.name())) return 1;
        var bound = test.expression(1);
        if (simpleName(bound)) {
            String name = bound.getText();
            if (!locals.containsKey(emitAddress(name)) || facts.writes.containsKey(name)
                    || facts.declared.contains(name)) return 1;
        } else if (tryFoldConstant(bound) == null) return 1;
        // Keep modestly sized counted loops in larger groups to reduce the
        // loop-control cost in tight arithmetic workloads such as the sample.
        return facts.cost <= 24 ? 16 : 8;
    }

    @Override public Void visitWhileStatement(Splc.WhileStatementContext ctx) {
        LoopFacts facts = new LoopFacts();
        facts.visit(ctx.expression());
        facts.visit(ctx.block());
        int factor = unrollFactor(ctx, facts);
        if (factor > 1) {
            int group = reduceCountedLoop(ctx, factor);
            if (group == 1) return null; // Every iteration was accounted for.
            if (group == 0) emitLoop(ctx, facts, factor);
        }
        // Also handles the zero-trip case and the remainder after the wide loop.
        emitLoop(ctx, facts, 1);
        return null;
    }

    private void emitLoop(Splc.WhileStatementContext ctx, LoopFacts facts, int factor) {
        String header = newLabel("while_cond");
        String body = newLabel("while_body");
        String end = newLabel("while_end");
        Edge start = jump(header);
        emitLabel(header);
        int phiPosition = ir.length();
        Map<String, String> phis = new LinkedHashMap<>();
        for (String name : facts.writes.keySet()) {
            String id = emitAddress(name);
            if (locals.containsKey(id)) {
                String phi = "%v" + tempCount++;
                phis.put(id, phi);
                locals.put(id, phi);
            }
        }

        String condition;
        if (factor == 1) {
            condition = emitCondition(ctx.expression());
        } else {
            // Widen before subtracting so a signed i32 boundary cannot wrap.
            String i = emitValue(ctx.expression().expression(0));
            String limit = emitValue(ctx.expression().expression(1));
            String wideI = instruction("sext i32 " + i + " to i64");
            String wideLimit = instruction("sext i32 " + limit + " to i64");
            String left = instruction("sub i64 " + wideLimit + ", " + wideI);
            condition = instruction("icmp sge i64 " + left + ", " + factor);
        }
        // A condition may itself update locals (including through && or ||).
        Edge exit = edge();
        emit("br i1 " + condition + ", label %" + body + ", label %" + end);
        emitLabel(body);
        if (factor == 1) {
            visit(ctx.block());
        } else {
            emitUnrolledBody(ctx, start, factor);
        }
        Edge back = jump(header);

        // Only now are the actual predecessor label and loop-carried values known.
        StringBuilder definitions = new StringBuilder();
        phis.forEach((id, phi) -> {
            definitions.append(phi).append(" = phi i32 [ ").append(start.values().get(id))
                    .append(", %").append(start.label()).append(" ]");
            if (back != null) definitions.append(", [ ").append(back.values().get(id))
                    .append(", %").append(back.label()).append(" ]");
            definitions.append('\n');
        });
        ir.insert(phiPosition, definitions);
        emitLabel(end);
        restore(exit);
    }

    private void emitUnrolledBody(Splc.WhileStatementContext ctx, Edge start, int factor) {
        String id = emitAddress(ctx.expression().expression(0).getText());
        String base = locals.get(id);
        String initial = start.values().get(id);
        boolean nonnegative = initial.matches("[0-9]{1,10}")
                && Long.parseLong(initial) <= Integer.MAX_VALUE;
        // unrollFactor proved the last statement is the unique i = i + 1.
        // Materialize each index independently of the previous copy's update.
        var statements = ctx.block().statement();
        var body = statements.subList(0, statements.size() - 1);
        for (int offset = 0; offset < factor; offset++) {
            String index = offset == 0 ? base : instruction("add i32 " + base + ", " + offset);
            locals.put(id, index);
            lanes.put(index, new Lane(base, offset, nonnegative));
            emitBlock(body);
        }
        locals.put(id, instruction("add i32 " + base + ", " + factor));
        lanes.clear();
    }

    // Only called for a proven unit-stride loop with invariant upper bound.
    // Return 0 for ordinary unrolling, 1 for a complete reduction, or the
    // period of a grouped reduction whose tail still needs the original loop.
    private int reduceCountedLoop(Splc.WhileStatementContext ctx, int factor) {
        var statements = ctx.block().statement();
        String counter = ctx.expression().expression(0).getText();
        String id = emitAddress(counter);
        Map<String, Integer> steps = new LinkedHashMap<>();
        int group = statements.stream().anyMatch(s -> s.ifStatement() != null) ? factor : 1;
        for (var statement : statements.subList(0, statements.size() - 1)) {
            Update change = update(statement);
            if (change == null && statement.ifStatement() != null) {
                change = periodicDelta(statement.ifStatement(), counter, group);
            } else if (change != null) {
                change = new Update(change.name(), change.step() * group);
            }
            if (change == null) return 0;
            String target = emitAddress(change.name());
            if (id.equals(target) || !locals.containsKey(target)) return 0;
            steps.merge(target, change.step(), Integer::sum);
        }
        // Signed comparison before subtraction permits an unsigned trip count
        // of up to 2^32-1. All updates use wrapping i32 arithmetic.
        String start = locals.get(id);
        String end = emitValue(ctx.expression().expression(1));
        String enters = instruction("icmp slt i32 " + start + ", " + end);
        String distance = instruction("sub i32 " + end + ", " + start);
        String count = instruction("select i1 " + enters + ", i32 " + distance + ", i32 0");
        String groups = group == 1 ? count
                : instruction("lshr i32 " + count + ", " + Integer.numberOfTrailingZeros(group));
        steps.forEach((target, step) -> {
            if (step == 0) return;
            String delta = instruction("mul i32 " + groups + ", " + step);
            locals.put(target, instruction("add i32 " + locals.get(target) + ", " + delta));
        });
        String covered = group == 1 ? count : instruction("and i32 " + count + ", " + (-group));
        locals.put(id, instruction("add i32 " + start + ", " + covered));
        return group;
    }

    // Every d consecutive integers contain exactly one multiple of d,
    // including intervals that cross zero. Other residues need signed rules.
    private Update periodicDelta(Splc.IfStatementContext branch, String counter, int factor) {
        var test = branch.expression();
        if (test.EQ() == null && test.NEQ() == null) return null;
        var mod = test.expression(0);
        if (mod.MOD() == null || !simpleName(mod.expression(0))
                || !counter.equals(mod.expression(0).getText())
                || !Integer.valueOf(0).equals(tryFoldConstant(test.expression(1)))) return null;
        Integer d = tryFoldConstant(mod.expression(1));
        if (d == null || d <= 0 || factor % d != 0) return null;
        if (branch.block(0).statement().size() != 1) return null;
        Update yes = update(branch.block(0).statement(0));
        if (yes == null) return null;
        int other = 0;
        if (branch.ELSE() != null) {
            if (branch.block(1).statement().size() != 1) return null;
            Update no = update(branch.block(1).statement(0));
            if (no == null || !yes.name().equals(no.name())) return null;
            other = no.step();
        }
        int hits = test.EQ() != null ? factor / d : factor - factor / d;
        return new Update(yes.name(), hits * yes.step() + (factor - hits) * other);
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
