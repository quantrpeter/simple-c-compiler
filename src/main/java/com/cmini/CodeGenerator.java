package com.cmini;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Walks the ANTLR parse tree and emits x86-64 machine code.
 *
 * Conventions:
 *   - every expression leaves its 32-bit value in eax
 *   - local variables live at [rbp + disp] (negative disp)
 *   - function arguments live above rbp (positive disp), pushed left-to-right
 *   - short-lived temporaries are spilled with push/pop
 */
public class CodeGenerator extends CBaseVisitor<Void> {

    /** Result of a compilation: machine code + entry-point offset within it. */
    public static class Result {
        public final byte[] code;
        public final int entryOffset;
        Result(byte[] code, int entryOffset) {
            this.code = code;
            this.entryOffset = entryOffset;
        }
    }

    private Assembler asm;
    private Map<String, Integer> scope;   // variable name -> rbp displacement
    private int nextOffset;               // next free local slot (bytes below rbp)
    private int labelCount;
    private final Deque<String[]> loopStack = new ArrayDeque<>(); // {breakLabel, continueLabel}
    private Set<String> definedFunctions;

    // ------------------------------------------------------------------

    public Result generate(CParser.ProgramContext program) {
        definedFunctions = new HashSet<>();
        for (CParser.FuncDefContext f : program.funcDef()) {
            definedFunctions.add(f.ID().getText());
        }
        if (!definedFunctions.contains("main")) {
            throw new RuntimeException("no main() function defined");
        }

        asm = new Assembler();
        labelCount = 0;

        // ---- _start: entry point. Calls main, then exits with its return value. ----
        int entry = asm.pos();
        asm.defineLabel("_start");
        asm.call("func_main");
        asm.bytes(0x89, 0xC7);      // mov edi, eax
        asm.movEaxImm(60);          // mov eax, 60  (SYS_exit)
        asm.syscall();              // exit(main's return value)

        // ---- user functions ----
        for (CParser.FuncDefContext f : program.funcDef()) {
            f.accept(this);
        }

        // ---- runtime support ----
        emitPrintInt();

        asm.resolve();
        return new Result(asm.toByteArray(), entry);
    }

    // ------------------------------------------------------------------
    // functions & statements
    // ------------------------------------------------------------------

    @Override
    public Void visitFuncDef(CParser.FuncDefContext ctx) {
        String name = ctx.ID().getText();
        scope = new HashMap<>();
        nextOffset = 4;
        loopStack.clear();

        int nParams = (ctx.paramList() != null) ? ctx.paramList().param().size() : 0;
        for (int i = 0; i < nParams; i++) {
            String pn = ctx.paramList().param(i).ID().getText();
            // args are pushed left-to-right as 8-byte registers, so each slot is
            // 8 bytes; arg_(i+1) lands at rbp + 16 + 8*(nParams-i-1)
            scope.put(pn, 16 + 8 * (nParams - i - 1));
        }

        asm.defineLabel("func_" + name);
        asm.pushRbp();
        asm.movRbpRsp();
        int framePatchPos = asm.subRspReserve();   // patched after the body

        ctx.compoundStmt().accept(this);

        // fall-through return value = 0
        asm.xorEaxEax();
        asm.leave();
        asm.ret_();

        int frame = ((nextOffset + 15) / 16) * 16; // 16-byte aligned
        asm.patchI32(framePatchPos, frame);
        return null;
    }

    @Override
    public Void visitVarDecl(CParser.VarDeclContext ctx) {
        String name = ctx.ID().getText();
        int disp = -nextOffset;
        nextOffset += 4;
        scope.put(name, disp);
        if (ctx.expression() != null) {
            ctx.expression().accept(this);          // eax = value
        } else {
            asm.xorEaxEax();                        // zero-init
        }
        asm.storeEaxToRbp(disp);
        return null;
    }

    @Override
    public Void visitExprStmt(CParser.ExprStmtContext ctx) {
        if (ctx.expression() != null) {
            ctx.expression().accept(this);
        }
        return null;
    }

    @Override
    public Void visitIfStmt(CParser.IfStmtContext ctx) {
        ctx.expression().accept(this);
        asm.testEaxEax();
        List<CParser.StmtContext> branches = ctx.stmt();
        String endLabel = newLabel();
        if (branches.size() == 2) {
            String elseLabel = newLabel();
            asm.jcc(0x84, elseLabel);               // jz else
            branches.get(0).accept(this);
            asm.jmp(endLabel);
            asm.defineLabel(elseLabel);
            branches.get(1).accept(this);
        } else {
            asm.jcc(0x84, endLabel);                // jz end
            branches.get(0).accept(this);
        }
        asm.defineLabel(endLabel);
        return null;
    }

    @Override
    public Void visitWhileStmt(CParser.WhileStmtContext ctx) {
        String start = newLabel();
        String end = newLabel();
        loopStack.push(new String[]{end, start});
        asm.defineLabel(start);
        ctx.expression().accept(this);
        asm.testEaxEax();
        asm.jcc(0x84, end);                         // jz end
        ctx.stmt().accept(this);
        asm.jmp(start);
        asm.defineLabel(end);
        loopStack.pop();
        return null;
    }

    @Override
    public Void visitReturnStmt(CParser.ReturnStmtContext ctx) {
        if (ctx.expression() != null) {
            ctx.expression().accept(this);
        } else {
            asm.xorEaxEax();
        }
        asm.leave();
        asm.ret_();
        return null;
    }

    @Override
    public Void visitBreakStmt(CParser.BreakStmtContext ctx) {
        if (loopStack.isEmpty()) throw new RuntimeException("'break' outside loop");
        asm.jmp(loopStack.peek()[0]);
        return null;
    }

    @Override
    public Void visitContinueStmt(CParser.ContinueStmtContext ctx) {
        if (loopStack.isEmpty()) throw new RuntimeException("'continue' outside loop");
        asm.jmp(loopStack.peek()[1]);
        return null;
    }

    // ------------------------------------------------------------------
    // expressions  (each leaves its value in eax)
    // ------------------------------------------------------------------

    @Override
    public Void visitExpression(CParser.ExpressionContext ctx) {
        ctx.assignExpr().accept(this);
        return null;
    }

    @Override
    public Void visitAssignExpr(CParser.AssignExprContext ctx) {
        Token op = findOpToken(ctx);
        if (op == null) {                            // not an assignment
            ctx.logicOr().accept(this);
            return null;
        }

        String name = findId(ctx.logicOr());
        Integer disp = scope.get(name);
        if (disp == null) throw new RuntimeException("undefined variable: " + name);
        String operator = op.getText();

        if (operator.equals("=")) {
            ctx.assignExpr().accept(this);           // eax = rhs
            asm.storeEaxToRbp(disp);
        } else {                                     // += -= *= /=
            asm.loadEaxFromRbp(disp);
            asm.pushRax();
            ctx.assignExpr().accept(this);           // eax = rhs
            asm.movEcxRax();
            asm.popRax();                            // eax = lhs, ecx = rhs
            switch (operator) {
                case "+=": asm.addEaxEcx(); break;
                case "-=": asm.subEaxEcx(); break;
                case "*=": asm.imulEaxEcx(); break;
                case "/=": asm.cdq(); asm.idivEcx(); break;
                default: throw new RuntimeException("bad operator " + operator);
            }
            asm.storeEaxToRbp(disp);
        }
        return null;
    }

    @Override
    public Void visitLogicOr(CParser.LogicOrContext ctx) {
        List<CParser.LogicAndContext> ops = ctx.logicAnd();
        if (ops.size() == 1) { ops.get(0).accept(this); return null; }
        String trueLabel = newLabel(), endLabel = newLabel();
        for (int i = 0; i < ops.size() - 1; i++) {
            ops.get(i).accept(this);
            asm.testEaxEax();
            asm.jcc(0x85, trueLabel);                // jnz true
        }
        ops.get(ops.size() - 1).accept(this);
        asm.testEaxEax();
        asm.jcc(0x85, trueLabel);
        asm.movEaxImm(0);
        asm.jmp(endLabel);
        asm.defineLabel(trueLabel);
        asm.movEaxImm(1);
        asm.defineLabel(endLabel);
        return null;
    }

    @Override
    public Void visitLogicAnd(CParser.LogicAndContext ctx) {
        List<CParser.LogicNotContext> ops = ctx.logicNot();
        if (ops.size() == 1) { ops.get(0).accept(this); return null; }
        String falseLabel = newLabel(), endLabel = newLabel();
        for (int i = 0; i < ops.size() - 1; i++) {
            ops.get(i).accept(this);
            asm.testEaxEax();
            asm.jcc(0x84, falseLabel);               // jz false
        }
        ops.get(ops.size() - 1).accept(this);
        asm.testEaxEax();
        asm.jcc(0x84, falseLabel);
        asm.movEaxImm(1);
        asm.jmp(endLabel);
        asm.defineLabel(falseLabel);
        asm.movEaxImm(0);
        asm.defineLabel(endLabel);
        return null;
    }

    @Override
    public Void visitLogicNot(CParser.LogicNotContext ctx) {
        if (ctx.logicNot() != null) {
            ctx.logicNot().accept(this);
            asm.testEaxEax();
            asm.setcc(0x94);                         // sete al
            asm.movzxEaxAl();
            return null;
        }
        ctx.comparison().accept(this);
        return null;
    }

    @Override
    public Void visitComparison(CParser.ComparisonContext ctx) {
        List<CParser.AdditiveContext> ops = ctx.additive();
        if (ops.size() == 1) { ops.get(0).accept(this); return null; }

        Token op = findOpToken(ctx);
        ops.get(0).accept(this);
        asm.pushRax();
        ops.get(1).accept(this);
        asm.movEcxRax();
        asm.popRax();                                // eax = left, ecx = right
        asm.cmpEaxEcx();

        int setcc;
        switch (op.getText()) {
            case "<":  setcc = 0x9C; break;
            case "<=": setcc = 0x9E; break;
            case ">":  setcc = 0x9F; break;
            case ">=": setcc = 0x9D; break;
            case "==": setcc = 0x94; break;
            case "!=": setcc = 0x95; break;
            default: throw new RuntimeException("bad comparison");
        }
        asm.setcc(setcc);
        asm.movzxEaxAl();
        return null;
    }

    @Override
    public Void visitAdditive(CParser.AdditiveContext ctx) {
        List<CParser.MultiplicativeContext> ops = ctx.multiplicative();
        ops.get(0).accept(this);
        List<String> opTexts = tokenTexts(ctx);
        for (int i = 1; i < ops.size(); i++) {
            String op = opTexts.get(i - 1);
            asm.pushRax();
            ops.get(i).accept(this);
            asm.movEcxRax();
            asm.popRax();                            // eax = left, ecx = right
            if (op.equals("+")) asm.addEaxEcx();
            else                asm.subEaxEcx();
        }
        return null;
    }

    @Override
    public Void visitMultiplicative(CParser.MultiplicativeContext ctx) {
        List<CParser.UnaryContext> ops = ctx.unary();
        ops.get(0).accept(this);
        List<String> opTexts = tokenTexts(ctx);
        for (int i = 1; i < ops.size(); i++) {
            String op = opTexts.get(i - 1);
            asm.pushRax();
            ops.get(i).accept(this);
            asm.movEcxRax();
            asm.popRax();                            // eax = left, ecx = right
            switch (op) {
                case "*": asm.imulEaxEcx(); break;
                case "/": asm.cdq(); asm.idivEcx(); break;
                case "%": asm.cdq(); asm.idivEcx(); asm.movEaxEdx(); break;
                default: throw new RuntimeException("bad operator " + op);
            }
        }
        return null;
    }

    @Override
    public Void visitUnary(CParser.UnaryContext ctx) {
        ParseTree first = ctx.getChild(0);
        if (first instanceof TerminalNode) {
            String t = ((TerminalNode) first).getSymbol().getText();
            if (t.equals("-")) { ctx.unary().accept(this); asm.negEax(); return null; }
            if (t.equals("+")) { ctx.unary().accept(this); return null; }
        }
        ctx.primary().accept(this);
        return null;
    }

    @Override
    public Void visitPrimary(CParser.PrimaryContext ctx) {
        if (ctx.INT_CONST() != null) {
            asm.movEaxImm(Integer.parseInt(ctx.INT_CONST().getText()));
            return null;
        }
        if (ctx.STRING() != null) {
            throw new RuntimeException("string literals are only allowed as printf format");
        }
        if (ctx.callExpr() != null) {
            return visitCallExpr(ctx.callExpr());
        }
        if (ctx.ID() != null) {
            String name = ctx.ID().getText();
            Integer disp = scope.get(name);
            if (disp == null) throw new RuntimeException("undefined variable: " + name);
            asm.loadEaxFromRbp(disp);
            return null;
        }
        ctx.expression().accept(this);               // ( expression )
        return null;
    }

    @Override
    public Void visitCallExpr(CParser.CallExprContext ctx) {
        String callee = ctx.ID().getText();
        List<CParser.AssignExprContext> args =
                (ctx.argList() != null) ? ctx.argList().assignExpr() : Collections.emptyList();

        if (callee.equals("printf")) {
            genPrintf(args);
            return null;
        }
        if (!definedFunctions.contains(callee)) {
            throw new RuntimeException("call to undefined function: " + callee);
        }

        for (CParser.AssignExprContext a : args) {
            a.accept(this);                          // eax = arg
            asm.pushRax();
        }
        asm.call("func_" + callee);
        if (!args.isEmpty()) {
            asm.bytes(0x48, 0x81, 0xC4);             // add rsp, 8*n (8-byte arg slots)
            asm.i32(8 * args.size());
        }
        return null;
    }

    // ------------------------------------------------------------------
    // printf builtin: prints each integer argument, newline if format has \n
    // ------------------------------------------------------------------

    private void genPrintf(List<CParser.AssignExprContext> args) {
        if (args.isEmpty()) return;
        String fmt = args.get(0).getText();          // raw source, e.g. "%d\n"
        boolean newline = fmt.contains("\\n") || fmt.contains("\n");
        for (int i = 1; i < args.size(); i++) {
            args.get(i).accept(this);                // eax = value
            asm.call("rt_print_int");
        }
        if (newline) emitNewline();
    }

    /** write(1, "\n", 1) using a pushed scratch byte. */
    private void emitNewline() {
        asm.movEaxImm(10);                           // mov eax, '\n'
        asm.pushRax();                               // push it
        asm.bytes(0x48, 0x89, 0xE6);                 // mov rsi, rsp
        asm.movEdxImm(1);                            // mov edx, 1
        asm.movEdiImm(1);                            // mov edi, 1 (stdout)
        asm.movEaxImm(1);                            // mov eax, 1 (SYS_write)
        asm.syscall();
        asm.bytes(0x48, 0x83, 0xC4, 0x08);           // add rsp, 8
    }

    // ------------------------------------------------------------------
    // runtime: rt_print_int  -- prints the signed integer in eax to stdout
    // ------------------------------------------------------------------

    private void emitPrintInt() {
        Assembler a = asm;
        a.defineLabel("rt_print_int");
        a.pushRbp();                                 // 55
        a.movRbpRsp();                               // 48 89 E5
        a.subRspImm32(64);                           // 48 81 EC 40 00 00 00

        // sign handling
        a.bytes(0x31, 0xFF);                         // xor edi, edi
        a.testEaxEax();                              // 85 C0
        a.jcc(0x89, "rt_pi_pos");                    // jns  (0F 89)
        a.bytes(0xF7, 0xD8);                         // neg eax
        a.movEdiImm(1);                              // edi = 1 (negative)
        a.defineLabel("rt_pi_pos");

        // [rbp-8] = 10 (digit index), esi = 10 (divisor)
        a.bytes(0xC7, 0x85); a.i32(-8); a.i32(10);   // mov dword [rbp-8], 10
        a.movEsiImm(10);                             // mov esi, 10

        a.defineLabel("rt_pi_loop");
        a.bytes(0x8B, 0x8D); a.i32(-8);              // mov ecx, [rbp-8]
        a.bytes(0x83, 0xE9, 0x01);                   // sub ecx, 1
        a.bytes(0x89, 0x8D); a.i32(-8);              // mov [rbp-8], ecx
        a.cdq();                                     // 99
        a.bytes(0xF7, 0xFE);                         // idiv esi  (eax/=10, edx=rem)
        a.bytes(0x83, 0xC2, 0x30);                   // add edx, '0'
        a.bytes(0x88, 0x94, 0x0D); a.i32(-56);       // mov [rbp+ecx-56], dl
        a.testEaxEax();
        a.jcc(0x85, "rt_pi_loop");                   // jnz

        // ecx now holds the index of the most-significant digit
        a.bytes(0x85, 0xFF);                         // test edi, edi
        a.jcc(0x84, "rt_pi_digits");                 // jz (no sign needed)
        a.bytes(0xC6, 0x85); a.i32(-60); a.b(45);    // mov byte [rbp-60], '-'
        a.bytes(0x48, 0x8D, 0xB5); a.i32(-60);       // lea rsi, [rbp-60]
        a.movEdxImm(1);
        a.movEdiImm(1);
        a.movEaxImm(1);
        a.syscall();
        a.defineLabel("rt_pi_digits");

        // write the digit buffer: len = 10 - start, buf = rbp-56+start.
        // reload start from [rbp-8]: the sign-write syscall clobbered ecx.
        a.bytes(0x8B, 0x8D); a.i32(-8);              // mov ecx, [rbp-8]
        a.movEdxImm(10);                             // mov edx, 10
        a.bytes(0x29, 0xCA);                         // sub edx, ecx
        a.bytes(0x48, 0x8D, 0xB5); a.i32(-56);       // lea rsi, [rbp-56]
        a.bytes(0x48, 0x01, 0xCE);                   // add rsi, rcx
        a.movEdiImm(1);
        a.movEaxImm(1);
        a.syscall();

        a.leave();                                   // C9
        a.ret_();                                    // C3
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private String newLabel() {
        return "L" + (++labelCount);
    }

    /** Text of every (terminal) operator token that is a direct child of `t`. */
    private List<String> tokenTexts(ParseTree t) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < t.getChildCount(); i++) {
            ParseTree c = t.getChild(i);
            if (c instanceof TerminalNode) {
                out.add(((TerminalNode) c).getSymbol().getText());
            }
        }
        return out;
    }

    /** The single operator token among the direct children of `t`, or null. */
    private Token findOpToken(ParseTree t) {
        Token op = null;
        for (int i = 0; i < t.getChildCount(); i++) {
            ParseTree c = t.getChild(i);
            if (c instanceof TerminalNode) op = ((TerminalNode) c).getSymbol();
        }
        return op;
    }

    /** Find the identifier token inside a (simple) left-hand-side expression. */
    private String findId(ParseTree t) {
        if (t instanceof TerminalNode) {
            Token sym = ((TerminalNode) t).getSymbol();
            return (sym.getType() == CParser.ID) ? sym.getText() : null;
        }
        for (int i = 0; i < t.getChildCount(); i++) {
            String r = findId(t.getChild(i));
            if (r != null) return r;
        }
        return null;
    }
}