// Generated from Splc.g4 by ANTLR 4.13.2
package generated;
import org.antlr.v4.runtime.tree.ParseTreeVisitor;

/**
 * This interface defines a complete generic visitor for a parse tree produced
 * by {@link SplcParser}.
 *
 * @param <T> The return type of the visit operation. Use {@link Void} for
 * operations with no return type.
 */
public interface SplcVisitor<T> extends ParseTreeVisitor<T> {
	/**
	 * Visit a parse tree produced by {@link SplcParser#program}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitProgram(SplcParser.ProgramContext ctx);
	/**
	 * Visit a parse tree produced by {@link SplcParser#globalDef}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitGlobalDef(SplcParser.GlobalDefContext ctx);
	/**
	 * Visit a parse tree produced by {@link SplcParser#type}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitType(SplcParser.TypeContext ctx);
	/**
	 * Visit a parse tree produced by {@link SplcParser#structDef}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitStructDef(SplcParser.StructDefContext ctx);
	/**
	 * Visit a parse tree produced by {@link SplcParser#fieldDef}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitFieldDef(SplcParser.FieldDefContext ctx);
	/**
	 * Visit a parse tree produced by {@link SplcParser#variableDecl}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitVariableDecl(SplcParser.VariableDeclContext ctx);
	/**
	 * Visit a parse tree produced by {@link SplcParser#arrayDimension}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitArrayDimension(SplcParser.ArrayDimensionContext ctx);
	/**
	 * Visit a parse tree produced by {@link SplcParser#globalVarDef}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitGlobalVarDef(SplcParser.GlobalVarDefContext ctx);
	/**
	 * Visit a parse tree produced by {@link SplcParser#localVarDef}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitLocalVarDef(SplcParser.LocalVarDefContext ctx);
	/**
	 * Visit a parse tree produced by {@link SplcParser#functionDef}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitFunctionDef(SplcParser.FunctionDefContext ctx);
	/**
	 * Visit a parse tree produced by {@link SplcParser#parameterList}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitParameterList(SplcParser.ParameterListContext ctx);
	/**
	 * Visit a parse tree produced by {@link SplcParser#parameter}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitParameter(SplcParser.ParameterContext ctx);
	/**
	 * Visit a parse tree produced by {@link SplcParser#block}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitBlock(SplcParser.BlockContext ctx);
	/**
	 * Visit a parse tree produced by {@link SplcParser#statement}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitStatement(SplcParser.StatementContext ctx);
	/**
	 * Visit a parse tree produced by {@link SplcParser#ifStatement}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitIfStatement(SplcParser.IfStatementContext ctx);
	/**
	 * Visit a parse tree produced by {@link SplcParser#whileStatement}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitWhileStatement(SplcParser.WhileStatementContext ctx);
	/**
	 * Visit a parse tree produced by {@link SplcParser#returnStatement}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitReturnStatement(SplcParser.ReturnStatementContext ctx);
	/**
	 * Visit a parse tree produced by {@link SplcParser#expressionStatement}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitExpressionStatement(SplcParser.ExpressionStatementContext ctx);
	/**
	 * Visit a parse tree produced by {@link SplcParser#expression}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitExpression(SplcParser.ExpressionContext ctx);
	/**
	 * Visit a parse tree produced by {@link SplcParser#argumentList}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitArgumentList(SplcParser.ArgumentListContext ctx);
}