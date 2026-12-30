package com.cmini;

import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Walks the ANTLR parse tree and emits x86-64 machine code.
 *
 * Conventions:
 *   - integer-like expressions (char/short/int/long/enum) leave a 32-bit
 *     value in eax; pointers leave a 64-bit value in rax
 *   - lvalue addresses are computed into rdi; loads/stores go through [rdi]
 *   - local variables live at [rbp - off]; parameters above rbp (pushed
 *     left-to-right as 8-byte registers); globals/statics/literals live in
 *     the data segment and are referenced through patched absolute addresses
 *   - short-lived temporaries are spilled with push/pop
 */
public class CodeGenerator {

    /** Result of a compilation: machine code + data segment + entry offset. */
    public static class Result {
        public final byte[] code;
        public final byte[] data;
        public final int entryOffset;
        Result(byte[] code, byte[] data, int entryOffset) {
            this.code = code; this.data = data; this.entryOffset = entryOffset;
        }
    }

    // ------------------------------------------------------------------
    // symbol tables
    // ------------------------------------------------------------------

    static class FuncSym {
        String name;
        Type ret;
        final List<Type> paramTypes = new ArrayList<>();
        boolean defined;
        boolean unspecifiedParams;   // K&R-style  f()
    }

    static class VarSym {
        Type type;
        boolean global;              // global or static (data segment)
        int dataRel;                 // global: offset in data segment
        int localOff;                // local: bytes below rbp
        boolean param;
        int paramDisp;               // param: offset above rbp
    }

    static class SpecResult {
        Type type;
        boolean isTypedef;
        boolean isStatic;
        List<CParser.SpecContext> specs;
    }

    static class DeclResult {
        String name;
        Type type;
        boolean isFunction;
        boolean unspecifiedParams;
        final List<Type> paramTypes = new ArrayList<>();
    }

    final Map<String, FuncSym> functions = new HashMap<>();
    final Map<String, VarSym> globals = new HashMap<>();
    final Map<String, Type> typedefs = new HashMap<>();
    final Map<String, Aggregate> aggregates = new HashMap<>();
    final Map<String, Long> enumConsts = new HashMap<>();
    final Map<String, Integer> globalConstVals = new HashMap<>();
    final Deque<Map<String, VarSym>> scopes = new ArrayDeque<>();
    final Map<String, Integer> literals = new HashMap<>();   // literal text -> data rel

    final DataSeg dataSeg = new DataSeg();
    final List<long[]> dataRelocs = new ArrayList<>();       // {targetRel, litRel}

    Assembler asm;
    final List<int[]> dataPatches = new ArrayList<>();       // {codePos, dataRel}
    int labelCount;
    final Deque<String[]> loopStack = new ArrayDeque<>();    // {breakLabel, continueLabel|null}
    int nextLocalOff;
    String curFunc;

    // ------------------------------------------------------------------

    public Result generate(CParser.ProgramContext program) {
        asm = new Assembler();
        labelCount = 0;

        // ---- pass 1: typedefs, aggregates, enums, functions, globals ----
        semanticPass(program);
        if (!functions.containsKey("main")) {
            throw err("no main() function defined");
        }

        // ---- _start: call main, then exit with its return value ----
        int entry = asm.pos();
        asm.defineLabel("_start");
        asm.call("func_main");
        asm.bytes(0x89, 0xC7);          // mov edi, eax
        asm.movEaxImm(60);              // SYS_exit
        asm.syscall();

        // ---- pass 2: function bodies ----
        for (CParser.ItemContext item : program.item()) {
            if (item.compoundStmt() != null) genFuncDef(item);
        }

        emitRuntime();

        // ---- finalize: patch data references now that sizes are known ----
        int codeLen = asm.pos();
        long dataBase = 0x400000L + 120 + codeLen;
        for (int[] p : dataPatches) asm.patchI32(p[0], (int) (dataBase + p[1]));
        for (long[] r : dataRelocs) dataSeg.setI64((int) r[0], dataBase + r[1]);
        asm.resolve();
        return new Result(asm.toByteArray(), dataSeg.build(), entry);
    }

    // ------------------------------------------------------------------
    // pass 1: semantic analysis
    // ------------------------------------------------------------------

    private void semanticPass(CParser.ProgramContext program) {
        for (CParser.ItemContext item : program.item()) {
            if (item.compoundStmt() != null) {
                // ---- function definition ----
                CParser.DeclaratorContext d = item.declarator();
                String name = d.ID().getText();
                FuncSym fs = new FuncSym();
                fs.name = name;
                fs.defined = true;
                fs.ret = specToType(item.spec()).type;
                for (CParser.PostfixDeclContext pd : d.postfixDecl()) {
                    if ("(".equals(firstToken(pd))) {
                        // function declarator
                        if (pd.paramList() == null) {
                            fs.unspecifiedParams = true;
                        } else {
                            for (CParser.ParamDeclContext p : pd.paramList().paramDecl()) {
                                Type pt = paramType(p);
                                if (pt != null) fs.paramTypes.add(pt);
                            }
                        }
                    }
                }
                functions.put(name, fs);
            } else {
                // ---- declaration / typedef / prototype ----
                SpecResult sr = specToType(item.spec());
                if (item.initDeclList() == null) continue;
                for (CParser.InitDeclContext idl : item.initDeclList().initDecl()) {
                    DeclResult dr = parseDeclarator(idl.declarator(), sr.type);
                    if (dr.isFunction) {
                        FuncSym fs = functions.get(dr.name);
                        if (fs == null) {
                            fs = new FuncSym();
                            fs.name = dr.name;
                            fs.ret = sr.type;
                            fs.unspecifiedParams = dr.unspecifiedParams;
                            fs.paramTypes.addAll(dr.paramTypes);
                            functions.put(dr.name, fs);
                        }
                    } else if (sr.isTypedef) {
                        typedefs.put(dr.name, dr.type);
                    } else {
                        declareGlobal(dr.name, dr.type, idl.initializer());
                    }
                }
            }
        }
    }

    /** Type of one parameter declaration; null for a bare `void` parameter. */
    private Type paramType(CParser.ParamDeclContext p) {
        Type pt = specToType(p.spec()).type;
        if (p.declarator() != null) {
            pt = parseDeclarator(p.declarator(), pt).type;
        } else if (pt.kind == Type.Kind.VOID) {
            return null;                          // f(void) -> no parameters
        }
        if (pt.kind == Type.Kind.ARRAY) pt = Type.ptr(pt.elem);   // array param decays
        return pt;
    }

    private SpecResult specToType(List<CParser.SpecContext> specs) {
        SpecResult sr = new SpecResult();
        sr.specs = specs;
        Type.Kind kind = null;
        boolean uns = false;
        int longs = 0;
        Aggregate aggAgg = null;
        Type td = null;
        boolean enumSeen = false;
        for (CParser.SpecContext s : specs) {
            if (s.structSpec() != null) {
                CParser.StructSpecContext ss = s.structSpec();
                aggAgg = resolveAggregate(ss.ID() != null ? ss.ID().getText() : "",
                        false, ss.memberList());
                continue;
            }
            if (s.unionSpec() != null) {
                CParser.UnionSpecContext us = s.unionSpec();
                aggAgg = resolveAggregate(us.ID() != null ? us.ID().getText() : "",
                        true, us.memberList());
                continue;
            }
            if (s.enumSpec() != null)   { resolveEnum(s.enumSpec()); enumSeen = true; continue; }
            String w = firstToken(s);
            if (w == null) throw err("malformed type specifier");
            switch (w) {
                case "void":     kind = Type.Kind.VOID; break;
                case "char":     kind = Type.Kind.CHAR; break;
                case "short":    kind = Type.Kind.SHORT; break;
                case "int":      kind = Type.Kind.INT; break;
                case "long":     longs++; break;
                case "signed":   uns = false; break;
                case "unsigned": uns = true; break;
                case "float":
                case "double":   throw err("floating-point types are not supported");
                case "const":
                case "volatile":
                case "register":
                case "auto":     break;
                case "static":   sr.isStatic = true; break;
                case "extern":   break;
                case "typedef":  sr.isTypedef = true; break;
                default:
                    td = typedefs.get(w);
                    if (td == null) throw err("unknown type name: " + w);
                    break;
            }
        }
        if (kind != null && aggAgg != null) throw err("conflicting type specifiers");
        if (enumSeen) { sr.type = Type.INT; return sr; }
        if (aggAgg != null) {
            if (!aggAgg.laidOut) {
                throw err("incomplete type: " + (aggAgg.isUnion ? "union " : "struct ") + aggAgg.name);
            }
            sr.type = aggType(aggAgg, aggAgg.isUnion);
            return sr;
        }
        if (td != null) {
            if (kind != null || longs > 0) throw err("conflicting type specifiers");
            sr.type = td;
            return sr;
        }
        if (longs == 2) throw err("long long is not supported");
        Type.Kind k;
        if (longs == 1) k = Type.Kind.LONG;
        else if (kind != null) k = kind;
        else k = Type.Kind.INT;                  // e.g. `unsigned x;`
        switch (k) {
            case VOID:  sr.type = Type.VOID; break;
            case CHAR:  sr.type = uns ? Type.UCHAR : Type.CHAR; break;
            case SHORT: sr.type = uns ? Type.USHORT : Type.SHORT; break;
            case INT:   sr.type = uns ? Type.UINT : Type.INT; break;
            case LONG:  sr.type = uns ? Type.ULONG : Type.LONG; break;
            default: throw err("unsupported type");
        }
        return sr;
    }

    private Aggregate resolveAggregate(String tag, boolean isUnion, CParser.MemberListContext members) {
        Aggregate agg = aggregates.get(tag);
        if (agg == null) {
            agg = new Aggregate(tag, isUnion);
            aggregates.put(tag, agg);            // register before members (self-reference)
        }
        if (agg.isUnion != isUnion) throw err("tag " + tag + " used as both struct and union");
        if (members != null) {
            for (CParser.MemberContext m : members.member()) {
                Type mbase = specToType(m.spec()).type;
                if (m.initDeclList() == null) continue;
                for (CParser.InitDeclContext idl : m.initDeclList().initDecl()) {
                    DeclResult dr = parseDeclarator(idl.declarator(), mbase);
                    if (dr.isFunction) throw err("function member not supported");
                    if (dr.type.isAgg() && !dr.type.agg.laidOut) {
                        throw err("incomplete member type");
                    }
                    agg.members.add(new Aggregate.Member(dr.name, dr.type));
                }
            }
            agg.layout();
        }
        return agg;
    }

    private Type aggType(Aggregate agg, boolean isUnion) {
        Type t = new Type(isUnion ? Type.Kind.UNION : Type.Kind.STRUCT, Math.max(agg.size, 1));
        t.agg = agg;
        return t;
    }

    private void resolveEnum(CParser.EnumSpecContext e) {
        long next = 0;
        for (CParser.EnumeratorContext en : e.enumerator()) {
            String n = en.ID().getText();
            long v = (en.assignExpr() != null) ? constEval(en.assignExpr()) : next;
            enumConsts.put(n, v);
            next = v + 1;
        }
    }

    /** Extract the declared name from a declarator, descending through '*'
     *  productions (declarator: '*' declarator | ID postfixDecl*). null if none. */
    private String declName(CParser.DeclaratorContext d) {
        CParser.DeclaratorContext cur = d;
        while (cur != null && firstToken(cur) != null && firstToken(cur).equals("*")) {
            cur = cur.declarator();
        }
        return (cur != null && cur.ID() != null) ? cur.ID().getText() : null;
    }

    /** Parse  declarator: '*' declarator | ID postfixDecl*  against a base type. */
    private DeclResult parseDeclarator(CParser.DeclaratorContext d, Type base) {
        DeclResult dr = new DeclResult();
        CParser.DeclaratorContext cur = d;
        int stars = 0;
        while (firstToken(cur) != null && firstToken(cur).equals("*")) {
            stars++;
            cur = cur.declarator();
        }
        dr.name = cur.ID().getText();
        Type t = base;
        for (int i = 0; i < stars; i++) t = Type.ptr(t);
        // Array suffixes build the type from the INSIDE OUT: in `int c[2][3]`
        // the last suffix ([3]) describes the element type and the first ([2])
        // is the outermost dimension. Function suffixes are order-independent.
        List<CParser.PostfixDeclContext> pds = cur.postfixDecl();
        for (int pi = pds.size() - 1; pi >= 0; pi--) {
            CParser.PostfixDeclContext pd = pds.get(pi);
            String w = firstToken(pd);
            if (w != null && w.equals("(")) {
                dr.isFunction = true;
                if (pd.paramList() == null) {
                    dr.unspecifiedParams = true;
                } else {
                    for (CParser.ParamDeclContext p : pd.paramList().paramDecl()) {
                        Type pt = paramType(p);
                        if (pt != null) dr.paramTypes.add(pt);
                    }
                }
            } else {
                int dim = -1;
                if (pd.expression() != null) dim = (int) constEval(pd.expression());
                t = Type.arr(t, dim);
            }
        }
        dr.type = t;
        return dr;
    }

    // ---- global data -------------------------------------------------

    private void declareGlobal(String name, Type type, CParser.InitializerContext init) {
        if (globals.containsKey(name)) return;   // redeclaration; keep the first
        // array without dimension but with an initializer: size from it
        if (type.kind == Type.Kind.ARRAY && type.arrLen < 0) {
            if (init == null) {
                throw err("array dimension missing for '" + name + "'");
            }
            if (init.braceInit() != null) {
                type = Type.arr(type.elem, init.braceInit().initializer().size());
            } else if (init.assignExpr() != null && stringLitOf(init.assignExpr()) != null) {
                byte[] s = decodeString(stringLitOf(init.assignExpr()));
                type = Type.arr(type.elem, s.length + 1);   // + NUL
            } else {
                throw err("array dimension missing for '" + name + "'");
            }
        }
        VarSym v = new VarSym();
        v.type = type;
        v.global = true;
        v.dataRel = dataSeg.alloc(type.size);
        globals.put(name, v);
        if (init != null) {
            // remember constant scalar values so later constants can refer to them
            if (type.kind != Type.Kind.ARRAY && !type.isAgg()
                    && init.assignExpr() != null && stringLitOf(init.assignExpr()) == null) {
                globalConstVals.put(name, (int) constEval(init.assignExpr()));
            }
            initGlobalData(v, init);
        }
    }

    private void initGlobalData(VarSym v, CParser.InitializerContext init) {
        writeInit(v.type, v.dataRel, init, 0);
    }

    /** Write a (constant) initializer into the data segment at `rel`. */
    private void writeInit(Type t, int rel, CParser.InitializerContext init, int depth) {
        if (depth > 32) throw err("initializer nested too deeply");
        if (t.kind == Type.Kind.ARRAY) {
            if (init.braceInit() != null) {
                List<CParser.InitializerContext> inits = init.braceInit().initializer();
                int n = Math.min(inits.size(), Math.max(t.arrLen, 0));
                for (int i = 0; i < n; i++) {
                    writeInit(t.elem, rel + i * t.elem.size, inits.get(i), depth + 1);
                }
            } else if (init.assignExpr() != null && stringLitOf(init.assignExpr()) != null) {
                byte[] s = decodeString(stringLitOf(init.assignExpr()));
                int len = Math.min(s.length + 1, t.size);
                dataSeg.setBytes(rel, Arrays.copyOf(s, len));
                // string bytes are copied directly into the data segment
            } else {
                throw err("invalid array initializer");
            }
            return;
        }
        if (t.isAgg()) {
            if (init.braceInit() == null) throw err("invalid struct initializer");
            List<CParser.InitializerContext> inits = init.braceInit().initializer();
            for (int i = 0; i < inits.size() && i < t.agg.members.size(); i++) {
                Aggregate.Member m = t.agg.members.get(i);
                writeInit(m.type, rel + m.offset, inits.get(i), depth + 1);
            }
            return;
        }
        // scalar
        if (init.braceInit() != null) {
            List<CParser.InitializerContext> inits = init.braceInit().initializer();
            if (inits.isEmpty()) throw err("empty initializer");
            init = inits.get(0);
        }
        if (init.assignExpr() != null && stringLitOf(init.assignExpr()) != null) {
            if (!t.isPtr()) throw err("string initializer for non-pointer");
            byte[] s = decodeString(stringLitOf(init.assignExpr()));
            int litRel = internLiteral(s);
            dataRelocs.add(new long[]{rel, litRel});
            return;
        }
        long val = constEval(init.assignExpr());
        writeScalarValue(t, rel, val);
    }

    private void writeScalarValue(Type t, int rel, long val) {
        switch (t.size) {
            case 1: dataSeg.buf[rel] = (byte) val; break;
            case 2: dataSeg.setI32(rel, (int) val); break;   // low 16 bits suffice
            case 8: dataSeg.setI64(rel, val); break;
            default: dataSeg.setI32(rel, (int) val); break;
        }
    }

    // ------------------------------------------------------------------
    // pass 2: functions & statements
    // ------------------------------------------------------------------

    private void genFuncDef(CParser.ItemContext item) {
        CParser.DeclaratorContext d = item.declarator();
        String name = d.ID().getText();
        FuncSym fs = functions.get(name);
        curFunc = name;
        scopes.push(new HashMap<>());
        nextLocalOff = 7;                 // first local lands at >= rbp-8
        loopStack.clear();

        // bind parameters
        int pi = 0;
        int n = fs.paramTypes.size();
        for (CParser.PostfixDeclContext pd : d.postfixDecl()) {
            if (pd.paramList() == null) continue;
            for (CParser.ParamDeclContext p : pd.paramList().paramDecl()) {
                if (pi >= n) break;
                String pn = declName(p.declarator());
                if (pn == null) pn = "arg" + pi;
                VarSym v = new VarSym();
                v.type = fs.paramTypes.get(pi);
                v.param = true;
                v.paramDisp = 16 + 8 * (n - 1 - pi);
                scopes.peek().put(pn, v);
                pi++;
            }
        }

        asm.defineLabel("func_" + name);
        asm.pushRbp();
        asm.movRbpRsp();
        int framePatch = asm.subRspReserve();

        genCompound(item.compoundStmt());

        asm.xorEaxEax();                         // fall-through return value
        asm.leave();
        asm.ret_();

        int frame = (nextLocalOff + 15) / 16 * 16;
        asm.patchI32(framePatch, frame);
        scopes.pop();
    }

    private void genCompound(CParser.CompoundStmtContext c) {
        scopes.push(new HashMap<>());
        for (CParser.BlockItemContext bi : c.blockItem()) {
            if (bi.blockDecl() != null) genBlockDecl(bi.blockDecl());
            else genStmt(bi.stmt());
        }
        scopes.pop();
    }

    private void genStmt(CParser.StmtContext ctx) {
        if (ctx.compoundStmt() != null)   { genCompound(ctx.compoundStmt()); return; }
        if (ctx.blockDecl() != null)      { genBlockDecl(ctx.blockDecl()); return; }
        if (ctx.ifStmt() != null)         { genIf(ctx.ifStmt()); return; }
        if (ctx.whileStmt() != null)      { genWhile(ctx.whileStmt()); return; }
        if (ctx.doStmt() != null)         { genDo(ctx.doStmt()); return; }
        if (ctx.forStmt() != null)        { genFor(ctx.forStmt()); return; }
        if (ctx.switchStmt() != null)     { genSwitch(ctx.switchStmt()); return; }
        if (ctx.returnStmt() != null)     { genReturn(ctx.returnStmt()); return; }
        if (ctx.breakStmt() != null)      { genBreak(); return; }
        if (ctx.continueStmt() != null)   { genContinue(); return; }
        if (ctx.gotoStmt() != null)       { asm.jmp(labelOf(ctx.gotoStmt().ID().getText())); return; }
        if (ctx.labelDef() != null) {
            asm.defineLabel(labelOf(ctx.labelDef().ID().getText()));
            genStmt(ctx.labelDef().stmt());
            return;
        }
        if (ctx.exprStmt() != null) {
            if (ctx.exprStmt().expression() != null) evalExpression(ctx.exprStmt().expression());
            return;
        }
        throw err("unsupported statement");
    }

    private String labelOf(String userLabel) {
        return "gl_" + curFunc + "_" + userLabel;
    }

    private void genBlockDecl(CParser.BlockDeclContext ctx) {
        SpecResult sr = specToType(ctx.spec());
        if (sr.isTypedef) {
            if (ctx.blockInitDeclList() == null) throw err("typedef without declarator");
            for (CParser.BlockInitDeclContext bid : ctx.blockInitDeclList().blockInitDecl()) {
                typedefs.put(flatten(bid).name, sr.type);
            }
            return;
        }
        if (ctx.blockInitDeclList() == null) return;
        for (CParser.BlockInitDeclContext bid : ctx.blockInitDeclList().blockInitDecl()) {
            FlatInit f = flatten(bid);
            Type t = sr.type;
            for (int i = 0; i < f.stars; i++) t = Type.ptr(t);
            // build multi-dimensional types from the inside out (see
            // parseDeclarator): the last suffix is the element type
            for (int si = f.suffixes.size() - 1; si >= 0; si--) {
                CParser.ArraySuffixContext as = f.suffixes.get(si);
                int dim = (as.expression() != null) ? (int) constEval(as.expression()) : -1;
                t = Type.arr(t, dim);
            }
            if (t.kind == Type.Kind.ARRAY && t.arrLen < 0) {
                if (f.init != null && f.init.assignExpr() != null && stringLitOf(f.init.assignExpr()) != null) {
                    t = Type.arr(t.elem, decodeString(stringLitOf(f.init.assignExpr())).length + 1);
                } else if (f.init != null && f.init.braceInit() != null) {
                    t = Type.arr(t.elem, f.init.braceInit().initializer().size());
                } else {
                    throw err("array dimension missing for '" + f.name + "'");
                }
            }
            if (t.isAgg() && !t.agg.laidOut) throw err("incomplete type for '" + f.name + "'");

            VarSym v = new VarSym();
            v.type = t;
            if (sr.isStatic) {
                v.global = true;
                v.dataRel = dataSeg.alloc(t.size);
                globals.put(f.name, v);
            } else {
                int align = Aggregate.alignOf(t);
                int size = Math.max(t.size, 1);
                // A local stored at [rbp-off] grows UPWARD toward rbp (the store
                // writes off..off+size-1 as negative displacements), so the next
                // local's base must clear this one's full size: off >= prevOff+size.
                nextLocalOff = (nextLocalOff + size + align - 1) / align * align;
                v.localOff = nextLocalOff;
                scopes.peek().put(f.name, v);
            }
            if (f.init != null) {
                if (sr.isStatic) {
                    // C89: a static initializer is a constant expression --
                    // bake it into the data segment so it runs exactly once
                    // (not on every pass through the declaration).
                    writeInit(t, v.dataRel, f.init, 0);
                } else {
                    asm.leaRdiRbp(-v.localOff);
                    initValueAt(t, f.init);
                }
            }
        }
    }

    static class FlatInit {
        int stars;
        String name;
        List<CParser.ArraySuffixContext> suffixes = Collections.emptyList();
        CParser.InitializerContext init;
    }

    private FlatInit flatten(CParser.BlockInitDeclContext b) {
        FlatInit f = new FlatInit();
        CParser.BlockInitDeclContext c = b;
        while (firstToken(c) != null && firstToken(c).equals("*")) {
            f.stars++;
            c = c.blockInitDecl();
        }
        f.name = c.ID().getText();
        f.suffixes = c.arraySuffix();
        f.init = c.initializer();
        return f;
    }

    /**
     * Initialize the object whose address is in rdi from an initializer.
     * Arrays/structs recurse positionally; scalars evaluate and store.
     */
    private void initValueAt(Type t, CParser.InitializerContext init) {
        if (t.kind == Type.Kind.ARRAY) {
            if (init.braceInit() != null) {
                List<CParser.InitializerContext> inits = init.braceInit().initializer();
                int n = Math.min(inits.size(), Math.max(t.arrLen, 0));
                for (int i = 0; i < n; i++) {
                    asm.pushRdi();
                    if (i > 0) {
                        asm.movEcxImm(i * t.elem.size);
                        asm.addRdiRcx();
                    }
                    initValueAt(t.elem, inits.get(i));
                    asm.popRdi();
                }
            } else if (init.assignExpr() != null && stringLitOf(init.assignExpr()) != null) {
                byte[] s = decodeString(stringLitOf(init.assignExpr()));
                int len = Math.min(s.length + 1, t.size);
                int litRel = internLiteral(s);
                int pos = asm.movEsiImmRes();
                dataPatches.add(new int[]{pos, litRel});
                asm.movEcxImm(len);
                asm.repMovsb();
            } else {
                throw err("invalid array initializer");
            }
            return;
        }
        if (t.isAgg()) {
            if (init.braceInit() == null) throw err("invalid struct initializer");
            List<CParser.InitializerContext> inits = init.braceInit().initializer();
            for (int i = 0; i < inits.size() && i < t.agg.members.size(); i++) {
                Aggregate.Member m = t.agg.members.get(i);
                asm.pushRdi();
                if (m.offset > 0) {
                    asm.movEcxImm(m.offset);
                    asm.addRdiRcx();
                }
                initValueAt(m.type, inits.get(i));
                asm.popRdi();
            }
            return;
        }
        // scalar
        if (init.braceInit() != null) {
            List<CParser.InitializerContext> inits = init.braceInit().initializer();
            if (inits.isEmpty()) throw err("empty initializer");
            init = inits.get(0);
        }
        if (init.assignExpr() != null && stringLitOf(init.assignExpr()) != null) {
            if (!t.isPtr()) throw err("string initializer for non-pointer");
            byte[] s = decodeString(stringLitOf(init.assignExpr()));
            int litRel = internLiteral(s);
            int pos = asm.movEaxImmRes();
            dataPatches.add(new int[]{pos, litRel});
            storeVar(t);
            return;
        }
        Type rt;
        asm.pushRdi();                              // keep the target address
        rt = evalAssign(init.assignExpr());         // (evaluation uses rdi itself)
        asm.popRdi();
        if (rt.kind == Type.Kind.VOID) throw err("void value not ignored");
        convertTo(rt, t);
        storeVar(t);
    }

    private void genIf(CParser.IfStmtContext ctx) {
        Type ct = evalExpression(ctx.expression());
        testCond(ct);
        List<CParser.StmtContext> branches = ctx.stmt();
        String endLabel = newLabel();
        if (branches.size() == 2) {
            String elseLabel = newLabel();
            asm.jcc(0x84, elseLabel);               // jz else
            genStmt(branches.get(0));
            asm.jmp(endLabel);
            asm.defineLabel(elseLabel);
            genStmt(branches.get(1));
        } else {
            asm.jcc(0x84, endLabel);                // jz end
            genStmt(branches.get(0));
        }
        asm.defineLabel(endLabel);
    }

    private void genWhile(CParser.WhileStmtContext ctx) {
        String start = newLabel();
        String end = newLabel();
        loopStack.push(new String[]{end, start});
        asm.defineLabel(start);
        Type ct = evalExpression(ctx.expression());
        testCond(ct);
        asm.jcc(0x84, end);
        genStmt(ctx.stmt());
        asm.jmp(start);
        asm.defineLabel(end);
        loopStack.pop();
    }

    private void genDo(CParser.DoStmtContext ctx) {
        String start = newLabel();
        String cont = newLabel();
        String end = newLabel();
        loopStack.push(new String[]{end, cont});
        asm.defineLabel(start);
        genStmt(ctx.stmt());
        asm.defineLabel(cont);
        Type ct = evalExpression(ctx.expression());
        testCond(ct);
        asm.jcc(0x85, start);                       // jnz start
        asm.defineLabel(end);
        loopStack.pop();
    }

    private void genFor(CParser.ForStmtContext ctx) {
        // The three optional parts are separated by ';' tokens; map each
        // expression child to its slot by counting semicolons before it.
        CParser.ExpressionContext initCtx = null, condCtx = null, contCtx = null;
        CParser.BlockDeclContext initDecl = null;
        int semis = 0;
        for (ParseTree c : ctx.children) {
            if (c instanceof TerminalNode) {
                if (((TerminalNode) c).getSymbol().getText().equals(";")) semis++;
                continue;
            }
            if (c instanceof CParser.BlockDeclContext) {
                initDecl = (CParser.BlockDeclContext) c;
            } else if (c instanceof CParser.ExpressionContext) {
                if (semis == 0) initCtx = (CParser.ExpressionContext) c;
                else if (semis == 1) condCtx = (CParser.ExpressionContext) c;
                else contCtx = (CParser.ExpressionContext) c;
            }
        }

        String top = newLabel(), cond = newLabel(), cont = newLabel(), end = newLabel();
        loopStack.push(new String[]{end, cont});
        asm.defineLabel(top);
        if (initDecl != null) genBlockDecl(initDecl);
        else if (initCtx != null) evalExpression(initCtx);

        asm.defineLabel(cond);
        if (condCtx != null) {
            Type ct = evalExpression(condCtx);
            testCond(ct);
            asm.jcc(0x84, end);
        }
        genStmt(ctx.stmt());

        asm.defineLabel(cont);
        if (contCtx != null) evalExpression(contCtx);
        asm.jmp(cond);                              // re-test (not re-init!)
        asm.defineLabel(end);
        loopStack.pop();
    }

    private void genSwitch(CParser.SwitchStmtContext ctx) {
        Type ct = evalExpression(ctx.expression());
        if (ct.isPtr()) throw err("switch on a pointer is not supported");

        // spill the controlling value into a temporary local (same allocation
        // rule as ordinary locals: clear the previous offset by this temp's size)
        nextLocalOff = (nextLocalOff + 4 + 3) / 4 * 4;
        int ctrlOff = nextLocalOff;
        asm.storeEaxRbp(-ctrlOff);

        String end = newLabel();
        loopStack.push(new String[]{end, null});    // break works, continue does not

        // comparison chain: one per case label
        List<String> caseLabels = new ArrayList<>();
        String defaultLabel = null;
        for (CParser.CaseItemContext ci : ctx.caseItem()) {
            if (ci.caseLabel() != null) {
                long k = constEval(ci.caseLabel().assignExpr());
                String cl = newLabel();
                caseLabels.add(cl);
                asm.loadEaxRbp(-ctrlOff);
                asm.cmpEaxImm((int) k);
                asm.jcc(0x84, cl);                  // je case
            } else {
                defaultLabel = newLabel();
            }
        }
        if (defaultLabel != null) asm.jmp(defaultLabel);
        else asm.jmp(end);

        int idx = 0;
        for (CParser.CaseItemContext ci : ctx.caseItem()) {
            if (ci.caseLabel() != null) asm.defineLabel(caseLabels.get(idx++));
            else asm.defineLabel(defaultLabel);
            for (CParser.StmtContext s : ci.stmt()) genStmt(s);
        }
        asm.defineLabel(end);
        loopStack.pop();
    }

    private void genReturn(CParser.ReturnStmtContext ctx) {
        if (ctx.expression() != null) {
            Type t = evalExpression(ctx.expression());
            if (t.kind == Type.Kind.VOID) throw err("void value not ignored");
        }
        asm.leave();
        asm.ret_();
    }

    private void genBreak() {
        if (loopStack.isEmpty() || loopStack.peek()[0] == null) {
            throw err("'break' outside loop/switch");
        }
        asm.jmp(loopStack.peek()[0]);
    }

    private void genContinue() {
        if (loopStack.isEmpty() || loopStack.peek()[1] == null) {
            throw err("'continue' outside loop");
        }
        asm.jmp(loopStack.peek()[1]);
    }

    // ------------------------------------------------------------------
    // expressions -- each returns the value's Type.
    // Integers are 32-bit in eax; pointers are 64-bit in rax.
    // ------------------------------------------------------------------

    private Type evalExpression(CParser.ExpressionContext ctx) {
        List<CParser.AssignExprContext> ops = ctx.assignExpr();
        Type t = evalAssign(ops.get(0));
        for (int i = 1; i < ops.size(); i++) t = evalAssign(ops.get(i));
        return t;
    }

    private Type evalAssign(CParser.AssignExprContext ctx) {
        CParser.ConditionalContext lhs = ctx.conditional();
        if (ctx.assignOp() == null) return evalConditional(lhs);

        String op = ctx.assignOp().getText();
        Type lt = emitLValueAddr(lhs);                 // address -> rdi
        if (op.equals("=")) {
            asm.pushRdi();
            Type rt = evalAssign(ctx.assignExpr());
            if (rt.kind == Type.Kind.VOID) throw err("void value not ignored");
            convertTo(rt, lt);
            asm.popRdi();
            storeVar(lt);
            return lt;
        }
        // compound assignment
        asm.pushRdi();
        Type rt = evalAssign(ctx.assignExpr());
        if (rt.kind == Type.Kind.VOID) throw err("void value not ignored");
        if (rt.isPtr()) asm.movRcxRax64();
        else            asm.movsxRcxFromEax();
        asm.popRdi();
        loadVar(lt);                                   // lhs -> eax/rax
        applyAssignOp(lt, op, rt);                     // result -> eax/rax
        storeVar(lt);
        return lt;
    }

    private void applyAssignOp(Type lt, String op, Type rt) {
        if (lt.isPtr()) {
            int esize = lt.elem.size;
            if (op.equals("+=")) { asm.imulRcxRcxImm(esize); asm.addRaxRcx(); }
            else if (op.equals("-=")) { asm.imulRcxRcxImm(esize); asm.subRaxRcx(); }
            else throw err("invalid pointer assignment " + op);
            return;
        }
        boolean uns = lt.uns || lt.kind == Type.Kind.LONG && rt.uns;
        switch (op) {
            case "+=": asm.addEaxEcx(); break;
            case "-=": asm.subEaxEcx(); break;
            case "*=": asm.imulEaxEcx(); break;
            case "/=":
                if (uns) { asm.movEdxImm(0); asm.divEcx32(); }
                else     { asm.cdq(); asm.idivEcx(); }
                break;
            case "%=":
                if (uns) { asm.movEdxImm(0); asm.divEcx32(); }
                else     { asm.cdq(); asm.idivEcx(); }
                asm.movEaxEdx();
                break;
            case "<<=": asm.shlEaxCl(); break;
            case ">>=": if (uns) asm.shrEaxCl(); else asm.sarEaxCl(); break;
            case "&=":  asm.andEaxEcx(); break;
            case "|=":  asm.orEaxEcx();  break;
            case "^=":  asm.xorEaxEcx(); break;
            default: throw err("bad assignment operator " + op);
        }
    }

    private Type evalConditional(CParser.ConditionalContext ctx) {
        Type t = evalLogicOr(ctx.logicOrExpr());
        if (ctx.expression() == null) return t;
        String lelse = newLabel(), lend = newLabel();
        testCond(t);
        asm.jcc(0x84, lelse);
        Type t2 = evalExpression(ctx.expression());
        asm.jmp(lend);
        asm.defineLabel(lelse);
        evalConditional(ctx.conditional());
        asm.defineLabel(lend);
        return t2;
    }

    private Type evalLogicOr(CParser.LogicOrExprContext ctx) {
        List<CParser.LogicAndExprContext> ops = ctx.logicAndExpr();
        if (ops.size() == 1) return evalLogicAnd(ops.get(0));
        String tL = newLabel(), eL = newLabel();
        for (int i = 0; i < ops.size() - 1; i++) {
            Type t = evalLogicAnd(ops.get(i));
            testCond(t);
            asm.jcc(0x85, tL);
        }
        Type t = evalLogicAnd(ops.get(ops.size() - 1));
        testCond(t);
        asm.jcc(0x85, tL);
        asm.movEaxImm(0);
        asm.jmp(eL);
        asm.defineLabel(tL);
        asm.movEaxImm(1);
        asm.defineLabel(eL);
        return Type.INT;
    }

    private Type evalLogicAnd(CParser.LogicAndExprContext ctx) {
        List<CParser.BOrExprContext> ops = ctx.bOrExpr();
        if (ops.size() == 1) return evalBOr(ops.get(0));
        String fL = newLabel(), eL = newLabel();
        for (int i = 0; i < ops.size() - 1; i++) {
            Type t = evalBOr(ops.get(i));
            testCond(t);
            asm.jcc(0x84, fL);
        }
        Type t = evalBOr(ops.get(ops.size() - 1));
        testCond(t);
        asm.jcc(0x84, fL);
        asm.movEaxImm(1);
        asm.jmp(eL);
        asm.defineLabel(fL);
        asm.movEaxImm(0);
        asm.defineLabel(eL);
        return Type.INT;
    }

    // ---- bitwise / comparison / arithmetic chains ----

    private Type evalBOr(CParser.BOrExprContext ctx) {
        List<CParser.BXorExprContext> ops = ctx.bXorExpr();
        Type t = evalBXor(ops.get(0));
        for (int i = 1; i < ops.size(); i++) t = applyBinop(t, "|", ops.get(i));
        return t;
    }

    private Type evalBXor(CParser.BXorExprContext ctx) {
        List<CParser.BAndExprContext> ops = ctx.bAndExpr();
        Type t = evalBAnd(ops.get(0));
        for (int i = 1; i < ops.size(); i++) t = applyBinop(t, "^", ops.get(i));
        return t;
    }

    private Type evalBAnd(CParser.BAndExprContext ctx) {
        List<CParser.EqualityExprContext> ops = ctx.equalityExpr();
        Type t = evalEquality(ops.get(0));
        for (int i = 1; i < ops.size(); i++) t = applyBinop(t, "&", ops.get(i));
        return t;
    }

    private Type evalEquality(CParser.EqualityExprContext ctx) {
        List<CParser.RelationalExprContext> ops = ctx.relationalExpr();
        Type t = evalRelational(ops.get(0));
        for (int i = 1; i < ops.size(); i++) {
            String op = operatorAt(ctx, i - 1);
            t = applyBinop(t, op, ops.get(i));
        }
        return t;
    }

    private Type evalRelational(CParser.RelationalExprContext ctx) {
        List<CParser.ShiftExprContext> ops = ctx.shiftExpr();
        Type t = evalShift(ops.get(0));
        for (int i = 1; i < ops.size(); i++) {
            String op = operatorAt(ctx, i - 1);
            t = applyBinop(t, op, ops.get(i));
        }
        return t;
    }

    private Type evalShift(CParser.ShiftExprContext ctx) {
        List<CParser.AdditiveExprContext> ops = ctx.additiveExpr();
        Type t = evalAdditive(ops.get(0));
        for (int i = 1; i < ops.size(); i++) t = applyBinop(t, operatorAt(ctx, i - 1), ops.get(i));
        return t;
    }

    private Type evalAdditive(CParser.AdditiveExprContext ctx) {
        List<CParser.MultiplicativeExprContext> ops = ctx.multiplicativeExpr();
        Type t = evalMultiplicative(ops.get(0));
        for (int i = 1; i < ops.size(); i++) t = applyBinop(t, operatorAt(ctx, i - 1), ops.get(i));
        return t;
    }

    private Type evalMultiplicative(CParser.MultiplicativeExprContext ctx) {
        List<CParser.UnaryExprContext> ops = ctx.unaryExpr();
        Type t = evalUnary(ops.get(0));
        for (int i = 1; i < ops.size(); i++) t = applyBinop(t, operatorAt(ctx, i - 1), ops.get(i));
        return t;
    }

    /** The i-th operator token that is a direct child of `ctx` (0-based). */
    private String operatorAt(ParseTree ctx, int i) {
        int seen = 0;
        for (int j = 0; j < ctx.getChildCount(); j++) {
            ParseTree c = ctx.getChild(j);
            if (c instanceof TerminalNode) {
                if (seen == i) return ((TerminalNode) c).getSymbol().getText();
                seen++;
            }
        }
        throw err("internal: operator not found");
    }

    /**
     * Combine a binary operation. The left value is already evaluated
     * (eax if int-like, rax if pointer). Emits the evaluation of the right
     * operand and the operation itself; returns the result type.
     */
    private Type applyBinop(Type lt, String op, ParseTree rightCtx) {
        if (lt != null && lt.isAgg()) throw err("invalid operands: struct/union value");
        if (lt != null && lt.isPtr()) {
            asm.pushRax();
            Type rt = evalAny(rightCtx);
            if (rt.isAgg()) throw err("invalid operands: struct/union value");
            if (rt.isPtr()) {
                asm.movRcxRax64();
                asm.popRax();
                if (op.equals("==") || op.equals("!=")) {
                    asm.cmpRaxRcx();
                    return finishSetcc(op);
                }
                if (op.equals("-")) {
                    asm.subRaxRcx();
                    asm.movEcxImm(lt.elem.size);
                    asm.cqo();
                    asm.idivRcx();
                    return Type.INT;
                }
                throw err("invalid pointer operands for '" + op + "'");
            }
            asm.movsxRcxFromEax();
            asm.popRax();
            if (op.equals("+") || op.equals("-")) {
                asm.imulRcxRcxImm(lt.elem.size);
                if (op.equals("+")) asm.addRaxRcx(); else asm.subRaxRcx();
                return lt;
            }
            if (op.equals("==") || op.equals("!=")) {
                asm.cmpRaxRcx();
                return finishSetcc(op);
            }
            throw err("invalid pointer operands for '" + op + "'");
        }

        // left is int-like (or array-decayed pointer handled above)
        asm.movsxRaxFromEax();                    // sign-extend left into rax
        asm.pushRax();
        Type rt = evalAny(rightCtx);
        if (rt.isAgg()) throw err("invalid operands: struct/union value");
        if (rt.isPtr()) {
            if (!op.equals("+")) throw err("invalid operands for '" + op + "'");
            asm.movRcxRax64();                    // rcx = pointer
            asm.popRax();                         // rax = n (sign-extended)
            asm.imulRcxRcxImm(rt.elem.size);
            asm.addRaxRcx();
            return rt;
        }
        asm.movEcxRax();                          // ecx = right
        asm.popRax();                             // eax = left
        return intBinop(lt, op, rt);
    }

    private Type intBinop(Type lt, String op, Type rt) {
        Type res = usualArith(lt, rt);
        boolean uns = res.uns;
        switch (op) {
            case "+":  asm.addEaxEcx();  return res;
            case "-":  asm.subEaxEcx();  return res;
            case "*":  asm.imulEaxEcx(); return res;
            case "/":
                if (uns) { asm.movEdxImm(0); asm.divEcx32(); }
                else     { asm.cdq(); asm.idivEcx(); }
                return res;
            case "%":
                if (uns) { asm.movEdxImm(0); asm.divEcx32(); }
                else     { asm.cdq(); asm.idivEcx(); }
                asm.movEaxEdx();
                return res;
            case "&":  asm.andEaxEcx();  return res;
            case "|":  asm.orEaxEcx();   return res;
            case "^":  asm.xorEaxEcx();  return res;
            case "<<": asm.shlEaxCl();   return res;
            case ">>": if (uns) asm.shrEaxCl(); else asm.sarEaxCl(); return res;
            case "==": asm.cmpEaxEcx();  return finishSetcc(op);
            case "!=": asm.cmpEaxEcx();  return finishSetcc(op);
            case "<":  asm.cmpEaxEcx();  return finishSetccCmp(op, uns);
            case "<=": asm.cmpEaxEcx();  return finishSetccCmp(op, uns);
            case ">":  asm.cmpEaxEcx();  return finishSetccCmp(op, uns);
            case ">=": asm.cmpEaxEcx();  return finishSetccCmp(op, uns);
            default: throw err("bad operator " + op);
        }
    }

    private Type finishSetcc(String op) {
        asm.setcc(op.equals("==") ? 0x94 : 0x95);
        asm.movzxEaxAl();
        return Type.INT;
    }

    private Type finishSetccCmp(String op, boolean uns) {
        int cc;
        if (uns) {
            switch (op) {
                case "<":  cc = 0x92; break;
                case "<=": cc = 0x96; break;
                case ">":  cc = 0x97; break;
                default:   cc = 0x93; break;
            }
        } else {
            switch (op) {
                case "<":  cc = 0x9C; break;
                case "<=": cc = 0x9E; break;
                case ">":  cc = 0x9F; break;
                default:   cc = 0x9D; break;
            }
        }
        asm.setcc(cc);
        asm.movzxEaxAl();
        return Type.INT;
    }

    /** C89 usual arithmetic conversions (simplified: long is 32-bit here). */
    private Type usualArith(Type a, Type b) {
        Type pa = (a == null) ? Type.INT : a.promote();
        Type pb = (b == null) ? Type.INT : b.promote();
        boolean isLong = pa.kind == Type.Kind.LONG || pb.kind == Type.Kind.LONG;
        boolean uns = pa.uns || pb.uns;
        if (isLong) return uns ? Type.ULONG : Type.LONG;
        return uns ? Type.UINT : Type.INT;
    }

    // ---- unary / cast / postfix / primary ----

    private Type evalUnary(CParser.UnaryExprContext ctx) {
        ParseTree first = ctx.getChild(0);
        if (first instanceof TerminalNode) {
            String op = ((TerminalNode) first).getSymbol().getText();
            if (op.equals("sizeof")) {
                if (ctx.typeName() != null) {
                    Type st = sizeOfTypeName(ctx.typeName());
                    asm.movEaxImm(st.size);
                    return Type.INT;
                }
                Type t = inferType(ctx.castExpr());
                asm.movEaxImm(t.size);
                return Type.INT;
            }
            if (!op.equals("+") && !op.equals("-") && !op.equals("!") && !op.equals("~")
                    && !op.equals("++") && !op.equals("--") && !op.equals("*") && !op.equals("&")) {
                throw err("bad unary operator " + op);
            }
            Type t = evalAny(ctx.castExpr());
            switch (op) {
                case "+":
                    return t;
                case "-":
                    if (t.isPtr()) throw err("bad operand for unary '-'");
                    asm.negEax();
                    return t.promote();
                case "~":
                    if (t.isPtr()) throw err("bad operand for unary '~'");
                    asm.notEax();
                    return t.promote();
                case "!":
                    testCond(t);
                    asm.setcc(0x94);
                    asm.movzxEaxAl();
                    return Type.INT;
                case "*": {
                    if (t.kind == Type.Kind.ARRAY) t = Type.ptr(t.elem);
                    if (!t.isPtr()) throw err("indirection requires a pointer operand");
                    asm.movRdiRax();
                    loadVar(t.elem);
                    return t.elem;
                }
                case "&": {
                    Type lt = emitLValueAddr(ctx.castExpr());
                    asm.movRaxRdi();
                    return Type.ptr(lt);
                }
                case "++":
                case "--": {
                    Type lt = emitLValueAddr(ctx.castExpr());
                    asm.pushRdi();
                    loadVar(lt);
                    if (lt.isPtr()) {
                        if (op.equals("++")) asm.addRaxImm(lt.elem.size);
                        else                 asm.subRaxImm(lt.elem.size);
                    } else {
                        if (op.equals("++")) asm.addEaxImm(1);
                        else                 asm.subEaxImm(1);
                    }
                    asm.popRdi();
                    storeVar(lt);
                    return lt;
                }
            }
        }
        return evalAny(ctx.castExpr());
    }

    private Type evalCast(CParser.CastExprContext ctx) {
        if (ctx.typeName() == null) return evalAny(ctx.postfixExpr());  // no cast
        Type t = evalAny(ctx.castExpr());
        if (t.kind == Type.Kind.VOID) throw err("void value not ignored");
        Type target = typeNameType(ctx.typeName());
        convertTo(t, target);
        return target;
    }

    private Type evalPostfix(CParser.PostfixExprContext ctx) {
        CParser.PrimaryExprContext p = ctx.primaryExpr();
        // function call: primary must be a plain identifier
        if (p.ID() != null && !ctx.postfixOp().isEmpty()
                && "(".equals(firstToken(ctx.postfixOp().get(0)))) {
            return evalCall(p.ID().getText(), ctx.postfixOp().get(0).argList());
        }
        Type t = evalPrimary(p);
        for (CParser.PostfixOpContext op : ctx.postfixOp()) {
            String w = firstToken(op);
            if (w == null) throw err("malformed postfix expression");
            switch (w) {
                case "[": {
                    Type base = (t.kind == Type.Kind.ARRAY) ? Type.ptr(t.elem) : t;
                    if (!base.isPtr()) throw err("subscript requires an array or pointer");
                    asm.pushRax();
                    Type it = evalExpression(op.expression());
                    if (it.isPtr()) throw err("array index must be an integer");
                    asm.movsxRcxFromEax();
                    asm.popRax();
                    asm.imulRcxRcxImm(base.elem.size);
                    asm.addRaxRcx();                    // rax = &element
                    if (base.elem.kind == Type.Kind.ARRAY) {
                        t = Type.ptr(base.elem.elem);   // row decays to pointer
                    } else if (base.elem.isAgg()) {
                        t = base.elem;                  // struct lvalue: address in rax
                    } else {
                        asm.movRdiRax();
                        loadVar(base.elem);             // value -> eax/rax
                        t = base.elem;
                    }
                    break;
                }
                case ".":
                case "->": {
                    Type base = t;
                    if (w.equals("->")) {
                        if (!base.isPtr()) throw err("'->' requires a pointer operand");
                        base = base.elem;
                    }
                    if (!base.isAgg()) throw err("member reference requires a struct/union");
                    String mn = op.ID().getText();
                    Aggregate.Member m = base.agg.find(mn);
                    if (m == null) throw err("no member '" + mn + "' in " + base.str());
                    asm.addRaxImm(m.offset);                // rax = &member
                    if (m.type.isAgg() || m.type.kind == Type.Kind.ARRAY) {
                        t = m.type;                         // decays to address
                    } else {
                        asm.movRdiRax();
                        loadVar(m.type);                    // value -> eax/rax
                        t = m.type;
                    }
                    break;
                }
                case "++":
                case "--": {
                    if (t.kind == Type.Kind.ARRAY) throw err("cannot modify an array");
                    if (t.isAgg()) throw err("cannot modify a struct/union");
                    boolean inc = "++".equals(firstToken(op));
                    // By now rdi holds the lvalue address and eax/rax the
                    // current value (evalPrimary / the preceding postfix step
                    // loaded them). The expression result is the OLD value.
                    asm.pushRax();                              // old value
                    if (t.isPtr()) {
                        if (inc) asm.addRaxImm(t.elem.size);
                        else    asm.subRaxImm(t.elem.size);
                    } else {
                        if (inc) asm.addEaxImm(1);
                        else    asm.subEaxImm(1);
                    }
                    storeVar(t);                                // new value via [rdi]
                    asm.popRax();                               // result = old value
                    break;
                }
                case "(":
                    throw err("call through a non-function designator");
                default:
                    throw err("bad postfix operator " + w);
            }
        }
        return t;
    }

    private Type evalPrimary(CParser.PrimaryExprContext ctx) {
        if (ctx.INT_CONST() != null) {
            asm.movEaxImm(parseIntConst(ctx.INT_CONST().getText()));
            return Type.INT;
        }
        if (ctx.CHAR_CONST() != null) {
            asm.movEaxImm(decodeChar(ctx.CHAR_CONST().getText()));
            return Type.INT;
        }
        if (ctx.STRING() != null) {
            int rel = internLiteral(decodeString(ctx.STRING().getText()));
            int pos = asm.movEaxImmRes();
            dataPatches.add(new int[]{pos, rel});
            return Type.ptr(Type.CHAR);
        }
        if (ctx.expression() != null) {
            return evalExpression(ctx.expression());
        }
        if (ctx.ID() != null) {
            String name = ctx.ID().getText();
            VarSym v = lookupVar(name);
            if (v != null) {
                if (v.type.kind == Type.Kind.ARRAY || v.type.isAgg()) {
                    // designator decays to (or is) an address
                    if (v.param)      asm.leaRaxRbp(v.paramDisp);
                    else if (v.global) {
                        int pos = asm.movEaxImmRes();
                        dataPatches.add(new int[]{pos, v.dataRel});
                    } else             asm.leaRaxRbp(-v.localOff);
                    if (v.type.kind == Type.Kind.ARRAY) return Type.ptr(v.type.elem);
                    return v.type;
                }
                varAddrToRdi(v);
                loadVar(v.type);
                return v.type;
            }
            Long ec = enumConsts.get(name);
            if (ec != null) {
                asm.movEaxImm(ec.intValue());
                return Type.INT;
            }
            throw err("undefined identifier: " + name);
        }
        throw err("malformed primary expression");
    }

    private Type evalCall(String name, CParser.ArgListContext argList) {
        if (name.equals("printf")) return genPrintf(argList);
        FuncSym fs = functions.get(name);
        if (fs == null) throw err("call to undeclared function: " + name);
        if (fs.ret.isAgg()) throw err("returning a struct is not supported");
        List<CParser.AssignExprContext> args =
                (argList != null) ? argList.assignExpr() : Collections.emptyList();
        if (!fs.unspecifiedParams && args.size() != fs.paramTypes.size()) {
            throw err(name + ": expected " + fs.paramTypes.size() + " argument(s), got " + args.size());
        }
        for (int i = 0; i < args.size(); i++) {
            Type pt = (i < fs.paramTypes.size()) ? fs.paramTypes.get(i) : Type.INT;
            if (pt.isAgg()) throw err("passing a struct is not supported");
            Type at = evalAssign(args.get(i));
            if (at.kind == Type.Kind.VOID) throw err("void value not ignored");
            convertTo(at, pt);
            asm.pushRax();
        }
        asm.call("func_" + name);
        if (!args.isEmpty()) asm.addRspImm(8 * args.size());
        return fs.ret;
    }

    // ---- printf builtin ------------------------------------------------

    private Type genPrintf(CParser.ArgListContext argList) {
        List<CParser.AssignExprContext> args =
                (argList != null) ? argList.assignExpr() : Collections.emptyList();
        if (args.isEmpty() || stringLitOf(args.get(0)) == null) {
            throw err("printf: first argument must be a string literal");
        }
        byte[] fmt = decodeString(stringLitOf(args.get(0)));
        int n = args.size() - 1;

        // push the value arguments (left to right)
        for (int i = 1; i <= n; i++) {
            Type at = evalAssign(args.get(i));
            if (at.kind == Type.Kind.VOID) throw err("void value not ignored");
            asm.pushRax();
        }

        // walk the format string
        StringBuilder lit = new StringBuilder();
        int k = 1;
        for (int i = 0; i < fmt.length; ) {
            byte c = fmt[i];
            if (c != '%') { lit.append((char) (c & 0xFF)); i++; continue; }
            flushLiteral(lit);
            i++;
            while (i < fmt.length && "-+ #0123456789lh".indexOf((char) (fmt[i] & 0xFF)) >= 0) {
                char fc = (char) (fmt[i] & 0xFF);
                if (fc == '.' || fc == '*') throw err("unsupported printf feature");
                i++;
            }
            if (i >= fmt.length) throw err("truncated '%' in printf format");
            int conv = fmt[i++] & 0xFF;
            int disp = 8 * (n - k);
            k++;
            switch (conv) {
                case 'd': case 'i': asm.loadEaxRsp(disp); asm.call("rt_print_int");  break;
                case 'u':           asm.loadEaxRsp(disp); asm.call("rt_print_uint"); break;
                case 'x': case 'X':
                    asm.movEdxImm(conv == 'X' ? 1 : 0);
                    asm.loadEaxRsp(disp);
                    asm.call("rt_print_hex");
                    break;
                case 'o':           asm.loadEaxRsp(disp); asm.call("rt_print_oct");  break;
                case 'c':           asm.loadEaxRsp(disp); asm.call("rt_print_char"); break;
                case 's':
                    asm.loadRaxRsp(disp);
                    asm.movRdiRax();
                    asm.call("rt_print_str");
                    break;
                case '%': lit.append('%'); break;
                default: throw err("unsupported printf conversion '%" + (char) conv + "'");
            }
        }
        flushLiteral(lit);
        if (n > 0) asm.addRspImm(8 * n);
        return Type.INT;
    }

    private void flushLiteral(StringBuilder lit) {
        if (lit.length() == 0) return;
        byte[] s = lit.toString().getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        int rel = internLiteral(s);
        int pos = asm.movEdiImmRes();
        dataPatches.add(new int[]{pos, rel});
        asm.call("rt_print_str");
        lit.setLength(0);
    }

    // ------------------------------------------------------------------
    // lvalues: emit the address of an lvalue into rdi; return its type
    // ------------------------------------------------------------------

    private Type emitLValueAddr(ParseTree t) {
        // descend single-child wrapper chains
        while (t instanceof CParser.ConditionalContext
                || t instanceof CParser.LogicOrExprContext
                || t instanceof CParser.LogicAndExprContext
                || t instanceof CParser.BOrExprContext
                || t instanceof CParser.BXorExprContext
                || t instanceof CParser.BAndExprContext
                || t instanceof CParser.EqualityExprContext
                || t instanceof CParser.RelationalExprContext
                || t instanceof CParser.ShiftExprContext
                || t instanceof CParser.AdditiveExprContext
                || t instanceof CParser.MultiplicativeExprContext
                || t instanceof CParser.UnaryExprContext
                || t instanceof CParser.CastExprContext) {
            if (t.getChildCount() != 1) break;
            t = t.getChild(0);
        }

        if (t instanceof CParser.UnaryExprContext u) {
            String op = (u.getChild(0) instanceof TerminalNode)
                    ? ((TerminalNode) u.getChild(0)).getSymbol().getText() : null;
            if ("*".equals(op)) {
                Type pt = evalAny(u.castExpr());
                if (pt.kind == Type.Kind.ARRAY) pt = Type.ptr(pt.elem);
                if (!pt.isPtr()) throw err("indirection requires a pointer operand");
                asm.movRdiRax();
                return pt.elem;
            }
            throw err("assignment to non-lvalue");
        }
        if (t instanceof CParser.CastExprContext c) {
            if (c.typeName() != null) throw err("assignment to a cast is not an lvalue");
            return emitLValueAddr(c.postfixExpr());
        }
        if (t instanceof CParser.PostfixExprContext px) {
            CParser.PrimaryExprContext p = px.primaryExpr();
            // base address in rax
            if (p.ID() != null) {
                VarSym v = lookupVar(p.ID().getText());
                if (v != null) {
                    if (v.type.isPtr() && !px.postfixOp().isEmpty()) {
                        // A pointer used as a subscript/member BASE is based on
                        // its VALUE (the pointee address), not on the address of
                        // the slot holding it -- covers pointer locals/globals
                        // and (decayed) array parameters alike. With no postfix
                        // op the designator is the pointer object itself and
                        // takes the address branches below.
                        varAddrToRdi(v);
                        loadVar(v.type);                 // pointer value -> rax
                    } else if (v.param) {
                        asm.leaRaxRbp(v.paramDisp);
                    } else if (v.global) {
                        int pos = asm.movEaxImmRes();
                        dataPatches.add(new int[]{pos, v.dataRel});
                    } else {
                        asm.leaRaxRbp(-v.localOff);
                    }
                } else if (enumConsts.containsKey(p.ID().getText())) {
                    throw err("assignment to non-lvalue");
                } else {
                    throw err("undefined identifier: " + p.ID().getText());
                }
            } else if (p.expression() != null) {
                emitLValueAddr(p.expression());
                asm.movRaxRdi();
            } else {
                throw err("assignment to non-lvalue");
            }

            Type bt = (p.ID() != null) ? typeOfName(p.ID().getText())
                    : (p.expression() != null ? inferType(p.expression()) : Type.VOID);
            for (CParser.PostfixOpContext op : px.postfixOp()) {
                String w = firstToken(op);
                if ("[".equals(w)) {
                    Type base = (bt.kind == Type.Kind.ARRAY) ? Type.ptr(bt.elem) : bt;
                    if (!base.isPtr()) throw err("subscript requires an array or pointer");
                    asm.pushRax();
                    evalExpression(op.expression());
                    asm.movsxRcxFromEax();
                    asm.popRax();
                    asm.imulRcxRcxImm(base.elem.size);
                    asm.addRaxRcx();
                    bt = base.elem;
                } else if (".".equals(w) || "->".equals(w)) {
                    Type base = bt;
                    if ("->".equals(w)) {
                        if (!base.isPtr()) throw err("'->' requires a pointer operand");
                        base = base.elem;
                    }
                    if (!base.isAgg()) throw err("member reference requires a struct/union");
                    Aggregate.Member m = base.agg.find(op.ID().getText());
                    if (m == null) throw err("no member '" + op.ID().getText() + "'");
                    asm.addRaxImm(m.offset);
                    bt = m.type;
                } else {
                    throw err("assignment to non-lvalue");
                }
            }
            asm.movRdiRax();
            return bt;
        }
        if (t instanceof CParser.PrimaryExprContext p && p.ID() != null) {
            VarSym v = lookupVar(p.ID().getText());
            if (v == null) throw err("undefined identifier: " + p.ID().getText());
            varAddrToRdi(v);
            return v.type;
        }
        throw err("assignment to non-lvalue");
    }

    private void varAddrToRdi(VarSym v) {
        if (v.param)             asm.leaRdiRbp(v.paramDisp);
        else if (v.global) {
            int pos = asm.movEdiImmRes();
            dataPatches.add(new int[]{pos, v.dataRel});
        }
        else                     asm.leaRdiRbp(-v.localOff);
    }

    // ---- type-aware load / store through [rdi] ----

    private void loadVar(Type t) {
        switch (t.kind) {
            case CHAR:  if (t.uns) asm.loadCharZxRdi(); else asm.loadCharSxRdi(); break;
            case SHORT: if (t.uns) asm.loadShortZxRdi(); else asm.loadShortSxRdi(); break;
            case INT:
            case LONG:
            case ENUM:  asm.loadEaxRdi(); break;
            case POINTER: asm.loadRaxRdi(); break;
            default: throw err("cannot load type " + t.str());
        }
    }

    private void storeVar(Type t) {
        switch (t.kind) {
            case CHAR:  asm.storeCharRdi(); break;
            case SHORT: asm.storeShortRdi(); break;
            case INT:
            case LONG:
            case ENUM:  asm.storeEaxRdi(); break;
            case POINTER: asm.storeRaxRdi(); break;
            default: throw err("cannot store type " + t.str());
        }
    }

    /** Convert the value in eax/rax from one type to another. */
    private void convertTo(Type from, Type to) {
        if (to.kind == Type.Kind.POINTER) return;          // pointer stays in rax
        if (from.kind == Type.Kind.POINTER) return;        // truncate to eax
        if (to.kind == Type.Kind.CHAR) {
            if (to.uns) asm.movzxEaxAl(); else asm.movsxEaxAl();
        } else if (to.kind == Type.Kind.SHORT) {
            if (to.uns) asm.movzxEaxAx(); else asm.movsxEaxAx();
        }
        // int/long: value is already 32-bit
    }

    private void testCond(Type t) {
        if (t != null && t.isPtr()) asm.testRaxRax();
        else                        asm.testEaxEax();
    }

    private VarSym lookupVar(String name) {
        for (Map<String, VarSym> sc : scopes) {
            VarSym v = sc.get(name);
            if (v != null) return v;
        }
        return globals.get(name);
    }

    private Type typeOfName(String name) {
        VarSym v = lookupVar(name);
        if (v != null) return v.type;
        if (enumConsts.containsKey(name)) return Type.INT;
        throw err("undefined identifier: " + name);
    }

    // ------------------------------------------------------------------
    // sizeof helpers
    // ------------------------------------------------------------------

    private Type sizeOfTypeName(CParser.TypeNameContext ctx) {
        SpecResult sr = specToType(ctx.spec());
        Type t = sr.type;
        // count pointer stars (sizeof(int *), sizeof(char **), ...)
        for (int i = 0; i < ctx.getChildCount(); i++) {
            if (ctx.getChild(i) instanceof TerminalNode
                    && "*".equals(((TerminalNode) ctx.getChild(i)).getSymbol().getText())) {
                t = Type.ptr(t);
            }
        }
        if (ctx.abstractRest() != null) {
            CParser.AbstractRestContext ar = ctx.abstractRest();
            if (ar.expression() != null) {
                int dim = (int) constEval(ar.expression());
                t = Type.arr(t, dim);
            }
            // abstract function types are not meaningful for sizeof
        }
        return t;
    }

    // ------------------------------------------------------------------
    // static type inference (used by sizeof on expressions)
    // ------------------------------------------------------------------

    private Type inferType(ParseTree t) {
        if (t instanceof CParser.PrimaryExprContext p) {
            if (p.INT_CONST() != null || p.CHAR_CONST() != null) return Type.INT;
            if (p.STRING() != null) return Type.ptr(Type.CHAR);
            if (p.ID() != null) return typeOfName(p.ID().getText());
            if (p.expression() != null) return inferType(p.expression());
            return Type.VOID;
        }
        if (t instanceof CParser.PostfixExprContext px) {
            Type bt = inferType(px.primaryExpr());
            for (CParser.PostfixOpContext op : px.postfixOp()) {
                String w = firstToken(op);
                if ("[".equals(w)) {
                    Type base = (bt.kind == Type.Kind.ARRAY) ? Type.ptr(bt.elem) : bt;
                    bt = base.elem;
                } else if (".".equals(w) || "->".equals(w)) {
                    Type base = bt;
                    if ("->".equals(w)) base = base.elem;
                    bt = base.agg.find(op.ID().getText()).type;
                } else if ("(".equals(w)) {
                    if (px.primaryExpr().ID() != null) {
                        FuncSym fs = functions.get(px.primaryExpr().ID().getText());
                        bt = (fs != null) ? fs.ret : Type.INT;
                    }
                }
                // ++/-- keep the type
            }
            return bt;
        }
        if (t instanceof CParser.UnaryExprContext u) {
            ParseTree first = u.getChild(0);
            if (first instanceof TerminalNode) {
                String op = ((TerminalNode) first).getSymbol().getText();
                if (op.equals("sizeof")) {
                    if (u.typeName() != null) return sizeOfTypeName(u.typeName());
                    return Type.INT;
                }
                Type ot = inferType(u.castExpr());
                switch (op) {
                    case "!": return Type.INT;
                    case "*":
                        if (ot.kind == Type.Kind.ARRAY) return ot.elem;
                        if (ot.isPtr()) return ot.elem;
                        throw err("indirection requires a pointer operand");
                    case "&": return Type.ptr(ot);
                    case "+": case "-": case "~": case "++": case "--":
                        return ot.promote();
                    default: return ot;
                }
            }
            return inferType(u.castExpr());
        }
        if (t instanceof CParser.CastExprContext c) {
            return (c.typeName() != null) ? typeNameType(c.typeName())
                                          : inferType(c.postfixExpr());
        }
        if (t instanceof CParser.ConditionalContext cond) {
            if (cond.expression() != null) return inferType(cond.expression());
            return inferType(cond.logicOrExpr());
        }
        if (t instanceof CParser.ExpressionContext e) return inferType(e.assignExpr(e.assignExpr().size() - 1));
        if (t instanceof CParser.AssignExprContext a) return inferType(a.conditional());
        if (t instanceof CParser.LogicOrExprContext || t instanceof CParser.LogicAndExprContext) {
            // a || b / a && b yields int; a single operand keeps its type
            List<? extends ParseTree> ops = childrenOfKind(t);
            if (ops.size() == 1) return inferType(ops.get(0));
            return Type.INT;
        }
        // generic binary chain fold
        List<ParseTree> operands = new ArrayList<>();
        List<String> ops = new ArrayList<>();
        for (int i = 0; i < t.getChildCount(); i++) {
            ParseTree c = t.getChild(i);
            if (c instanceof TerminalNode) ops.add(((TerminalNode) c).getSymbol().getText());
            else operands.add(c);
        }
        if (operands.isEmpty()) throw err("cannot infer type of expression");
        Type l = inferType(operands.get(0));
        for (int i = 1; i < operands.size(); i++) {
            Type r = inferType(operands.get(i));
            String op = ops.get(i - 1);
            switch (op) {
                case "==": case "!=": case "<": case ">": case "<=": case ">=":
                case "&&": case "||":
                    l = Type.INT; break;
                case "<<": case ">>":
                    l = l.promote(); break;
                case "&": case "|": case "^":
                    l = usualArith(l.promote(), r.promote()); break;
                case "+": case "-": {
                    Type lp = decay(l), rp = decay(r);
                    if (lp.isPtr() && !rp.isPtr()) { l = lp; break; }
                    if (!lp.isPtr() && rp.isPtr()) {
                        if (op.equals("+")) { l = rp; }
                        else throw err("invalid operands for '" + op + "'");
                        break;
                    }
                    if (lp.isPtr() && rp.isPtr()) {
                        if (op.equals("-")) { l = Type.INT; }
                        else throw err("invalid operands for '" + op + "'");
                        break;
                    }
                    l = usualArith(lp, rp); break;
                }
                default:
                    l = usualArith(decay(l), decay(r)); break;
            }
        }
        return l;
    }

    private List<? extends ParseTree> childrenOfKind(ParseTree t) {
        List<ParseTree> out = new ArrayList<>();
        for (int i = 0; i < t.getChildCount(); i++) {
            ParseTree c = t.getChild(i);
            if (!(c instanceof TerminalNode)) out.add(c);
        }
        return out;
    }

    private Type decay(Type t) {
        return (t.kind == Type.Kind.ARRAY) ? Type.ptr(t.elem) : t;
    }

    private Type typeNameType(CParser.TypeNameContext ctx) {
        return sizeOfTypeName(ctx);
    }

    // ------------------------------------------------------------------
    // constant expressions
    // ------------------------------------------------------------------

    private long constEval(ParseTree t) {
        if (t instanceof CParser.PrimaryExprContext p) {
            if (p.INT_CONST() != null) return parseIntConst(p.INT_CONST().getText());
            if (p.CHAR_CONST() != null) return decodeChar(p.CHAR_CONST().getText());
            if (p.ID() != null) {
                String n = p.ID().getText();
                if (enumConsts.containsKey(n)) return enumConsts.get(n);
                Integer gv = globalConstVals.get(n);
                if (gv != null) return gv;
                throw err("constant expression required: " + n);
            }
            if (p.expression() != null) return constEval(p.expression());
            throw err("constant expression required");
        }
        if (t instanceof CParser.UnaryExprContext u) {
            ParseTree first = u.getChild(0);
            if (first instanceof TerminalNode) {
                String op = ((TerminalNode) first).getSymbol().getText();
                if (op.equals("sizeof")) {
                    if (u.typeName() != null) return sizeOfTypeName(u.typeName()).size;
                    return inferType(u.castExpr()).size;
                }
                if (op.equals("*") || op.equals("&")) throw err("constant expression required");
                if (op.equals("++") || op.equals("--")) throw err("constant expression required");
                long v = constEval(u.castExpr());
                switch (op) {
                    case "-": return -v;
                    case "+": case "~": return op.equals("+") ? v : ~v;
                    case "!": return v == 0 ? 1 : 0;
                    default: throw err("bad operator in constant expression");
                }
            }
            return constEval(u.castExpr());
        }
        if (t instanceof CParser.CastExprContext c) {
            return (c.typeName() != null) ? constEval(c.castExpr())
                                          : constEval(c.postfixExpr());
        }
        if (t instanceof CParser.AssignExprContext a) {
            if (a.assignOp() != null) throw err("constant expression required");
            return constEval(a.conditional());
        }
        if (t instanceof CParser.ConditionalContext cond) {
            long c = constEval(cond.logicOrExpr());
            if (cond.expression() == null) return c;
            return c != 0 ? constEval(cond.expression()) : constEval(cond.conditional());
        }
        // generic binary fold
        List<ParseTree> operands = new ArrayList<>();
        List<String> ops = new ArrayList<>();
        for (int i = 0; i < t.getChildCount(); i++) {
            ParseTree c = t.getChild(i);
            if (c instanceof TerminalNode) ops.add(((TerminalNode) c).getSymbol().getText());
            else operands.add(c);
        }
        if (operands.isEmpty()) throw err("constant expression required");
        long v = constEval(operands.get(0));
        for (int i = 1; i < operands.size(); i++) {
            long r = constEval(operands.get(i));
            v = applyConstOp(ops.get(i - 1), v, r);
        }
        return v;
    }

    private long applyConstOp(String op, long a, long b) {
        switch (op) {
            case "+": return a + b;
            case "-": return a - b;
            case "*": return a * b;
            case "/": if (b == 0) throw err("division by zero"); return a / b;
            case "%": if (b == 0) throw err("division by zero"); return a % b;
            case "&": return a & b;
            case "|": return a | b;
            case "^": return a ^ b;
            case "<<": return a << b;
            case ">>": return a >> b;
            case "==": return a == b ? 1 : 0;
            case "!=": return a != b ? 1 : 0;
            case "<":  return a <  b ? 1 : 0;
            case ">":  return a >  b ? 1 : 0;
            case "<=": return a <= b ? 1 : 0;
            case ">=": return a >= b ? 1 : 0;
            case "&&": return (a != 0 && b != 0) ? 1 : 0;
            case "||": return (a != 0 || b != 0) ? 1 : 0;
            default: throw err("bad operator in constant expression: " + op);
        }
    }

    // ------------------------------------------------------------------
    // runtime support (hand-encoded helpers)
    // ------------------------------------------------------------------

    private void emitRuntime() {
        emitPrintInt();
        emitPrintUint();
        emitPrintHex();
        emitPrintOct();
        emitPrintChar();
        emitPrintStr();
    }

    /** rt_print_int: print the signed 32-bit integer in eax. */
    private void emitPrintInt() {
        Assembler a = asm;
        a.defineLabel("rt_print_int");
        a.pushRbp();
        a.movRbpRsp();
        a.subRspImm32(64);

        a.bytes(0x31, 0xFF);                         // xor edi, edi
        a.testEaxEax();
        a.jcc(0x89, "rt_pi_pos");                    // jns
        a.bytes(0xF7, 0xD8);                         // neg eax
        a.movEdiImm(1);
        a.defineLabel("rt_pi_pos");

        a.bytes(0xC7, 0x85); a.i32(-8); a.i32(10);   // mov dword [rbp-8], 10
        a.movEsiImm(10);

        a.defineLabel("rt_pi_loop");
        a.bytes(0x8B, 0x8D); a.i32(-8);              // mov ecx, [rbp-8]
        a.bytes(0x83, 0xE9, 0x01);                   // sub ecx, 1
        a.bytes(0x89, 0x8D); a.i32(-8);              // mov [rbp-8], ecx
        a.cdq();
        a.bytes(0xF7, 0xFE);                         // idiv esi
        a.bytes(0x83, 0xC2, 0x30);                   // add edx, '0'
        a.bytes(0x88, 0x94, 0x0D); a.i32(-56);       // mov [rbp+ecx-56], dl
        a.testEaxEax();
        a.jcc(0x85, "rt_pi_loop");

        a.bytes(0x85, 0xFF);                         // test edi, edi
        a.jcc(0x84, "rt_pi_digits");
        a.bytes(0xC6, 0x85); a.i32(-60); a.b(45);    // mov byte [rbp-60], '-'
        a.bytes(0x48, 0x8D, 0xB5); a.i32(-60);       // lea rsi, [rbp-60]
        a.movEdxImm(1);
        a.movEdiImm(1);
        a.movEaxImm(1);
        a.syscall();
        a.defineLabel("rt_pi_digits");

        a.bytes(0x8B, 0x8D); a.i32(-8);              // mov ecx, [rbp-8]
        a.movEdxImm(10);
        a.bytes(0x29, 0xCA);                         // sub edx, ecx
        a.bytes(0x48, 0x8D, 0xB5); a.i32(-56);       // lea rsi, [rbp-56]
        a.bytes(0x48, 0x01, 0xCE);                   // add rsi, rcx
        a.movEdiImm(1);
        a.movEaxImm(1);
        a.syscall();

        a.leave();
        a.ret_();
    }

    /** rt_print_uint: print the unsigned 32-bit integer in eax. */
    private void emitPrintUint() {
        Assembler a = asm;
        a.defineLabel("rt_print_uint");
        a.pushRbp();
        a.movRbpRsp();
        a.subRspImm32(64);

        a.bytes(0xC7, 0x85); a.i32(-8); a.i32(10);
        a.movEsiImm(10);

        a.defineLabel("rt_pu_loop");
        a.bytes(0x8B, 0x8D); a.i32(-8);
        a.bytes(0x83, 0xE9, 0x01);
        a.bytes(0x89, 0x8D); a.i32(-8);
        a.bytes(0x31, 0xD2);                         // xor edx, edx
        a.bytes(0xF7, 0xF6);                         // div esi
        a.bytes(0x83, 0xC2, 0x30);
        a.bytes(0x88, 0x94, 0x0D); a.i32(-56);
        a.testEaxEax();
        a.jcc(0x85, "rt_pu_loop");

        a.bytes(0x8B, 0x8D); a.i32(-8);
        a.movEdxImm(10);
        a.bytes(0x29, 0xCA);
        a.bytes(0x48, 0x8D, 0xB5); a.i32(-56);
        a.bytes(0x48, 0x01, 0xCE);
        a.movEdiImm(1);
        a.movEaxImm(1);
        a.syscall();
        a.leave();
        a.ret_();
    }

    /**
     * rt_print_hex: print eax as hexadecimal. The caller sets edx = 1 for
     * uppercase (A-F) or edx = 0 for lowercase (a-f); the flag is saved at
     * [rbp-12] because the digit loop reuses edx.
     */
    private void emitPrintHex() {
        Assembler a = asm;
        a.defineLabel("rt_print_hex");
        a.pushRbp();
        a.movRbpRsp();
        a.subRspImm32(64);

        a.bytes(0xC7, 0x85); a.i32(-8); a.i32(16);
        a.bytes(0x89, 0x95); a.i32(-12);             // mov [rbp-12], edx (case flag)
        a.movEsiImm(16);

        a.defineLabel("rt_ph_loop");
        a.bytes(0x8B, 0x8D); a.i32(-8);
        a.bytes(0x83, 0xE9, 0x01);
        a.bytes(0x89, 0x8D); a.i32(-8);
        a.bytes(0x89, 0xC2);                         // mov edx, eax
        a.bytes(0x83, 0xE2, 0x0F);                   // and edx, 15
        a.bytes(0x83, 0xFA, 0x0A);                   // cmp edx, 10
        a.jcc(0x82, "rt_ph_digit");                  // jb digit
        a.bytes(0x83, 0xBD); a.i32(-12); a.b(0);     // cmp dword [rbp-12], 0
        a.jcc(0x84, "rt_ph_lower");                  // je lowercase
        a.bytes(0x83, 0xC2, 0x37);                   // add edx, 'A'-10
        a.jmp("rt_ph_store");
        a.defineLabel("rt_ph_lower");
        a.bytes(0x83, 0xC2, 0x57);                   // add edx, 'a'-10
        a.defineLabel("rt_ph_store");
        a.bytes(0x88, 0x94, 0x0D); a.i32(-56);
        a.bytes(0xC1, 0xE8, 0x04);                   // shr eax, 4
        a.testEaxEax();
        a.jcc(0x85, "rt_ph_loop");
        a.jmp("rt_ph_out");
        a.defineLabel("rt_ph_digit");
        a.bytes(0x83, 0xC2, 0x30);                   // add edx, '0'
        a.jmp("rt_ph_store");
        a.defineLabel("rt_ph_out");

        a.bytes(0x8B, 0x8D); a.i32(-8);
        a.movEdxImm(16);
        a.bytes(0x29, 0xCA);
        a.bytes(0x48, 0x8D, 0xB5); a.i32(-56);
        a.bytes(0x48, 0x01, 0xCE);
        a.movEdiImm(1);
        a.movEaxImm(1);
        a.syscall();
        a.leave();
        a.ret_();
    }

    /** rt_print_oct: print eax as unsigned octal. */
    private void emitPrintOct() {
        Assembler a = asm;
        a.defineLabel("rt_print_oct");
        a.pushRbp();
        a.movRbpRsp();
        a.subRspImm32(64);

        a.bytes(0xC7, 0x85); a.i32(-8); a.i32(12);
        a.movEsiImm(8);

        a.defineLabel("rt_po_loop");
        a.bytes(0x8B, 0x8D); a.i32(-8);
        a.bytes(0x83, 0xE9, 0x01);
        a.bytes(0x89, 0x8D); a.i32(-8);
        a.bytes(0x89, 0xC2);                         // mov edx, eax
        a.bytes(0x83, 0xE2, 0x07);                   // and edx, 7
        a.bytes(0x83, 0xC2, 0x30);                   // add edx, '0'
        a.bytes(0x88, 0x94, 0x0D); a.i32(-56);
        a.bytes(0xC1, 0xE8, 0x03);                   // shr eax, 3
        a.testEaxEax();
        a.jcc(0x85, "rt_po_loop");

        a.bytes(0x8B, 0x8D); a.i32(-8);
        a.movEdxImm(12);
        a.bytes(0x29, 0xCA);
        a.bytes(0x48, 0x8D, 0xB5); a.i32(-56);
        a.bytes(0x48, 0x01, 0xCE);
        a.movEdiImm(1);
        a.movEaxImm(1);
        a.syscall();
        a.leave();
        a.ret_();
    }

    /** rt_print_char: write the single character in al. */
    private void emitPrintChar() {
        Assembler a = asm;
        a.defineLabel("rt_print_char");
        a.pushRax();                                 // 50
        a.bytes(0x48, 0x89, 0xE6);                   // mov rsi, rsp
        a.movEdxImm(1);
        a.movEdiImm(1);
        a.movEaxImm(1);
        a.syscall();
        a.popRax();                                  // 58
        a.ret_();
    }

    /** rt_print_str: write the NUL-terminated string at rdi. */
    private void emitPrintStr() {
        Assembler a = asm;
        a.defineLabel("rt_print_str");
        a.pushRbp();
        a.movRbpRsp();
        a.subRspImm32(32);
        a.bytes(0x48, 0x89, 0x7D, 0xF8);             // mov [rbp-8], rdi

        a.defineLabel("rt_ps_loop");
        a.bytes(0x0F, 0xB6, 0x0F);                   // movzx ecx, byte [rdi]
        a.bytes(0x85, 0xC9);                         // test ecx, ecx
        a.jcc(0x84, "rt_ps_done");
        a.bytes(0x48, 0xFF, 0xC7);                   // inc rdi
        a.jmp("rt_ps_loop");

        a.defineLabel("rt_ps_done");
        a.bytes(0x48, 0x89, 0xFA);                   // mov rdx, rdi
        a.bytes(0x48, 0x2B, 0x55, 0xF8);             // sub rdx, [rbp-8]
        a.jcc(0x84, "rt_ps_skip");                   // empty string -> no write
        a.bytes(0x48, 0x8B, 0x75, 0xF8);             // mov rsi, [rbp-8]
        a.movEdiImm(1);
        a.movEaxImm(1);
        a.syscall();
        a.defineLabel("rt_ps_skip");
        a.leave();
        a.ret_();
    }

    // ------------------------------------------------------------------
    // data segment & literal helpers
    // ------------------------------------------------------------------

    static class DataSeg {
        byte[] buf = new byte[256];
        int size;

        int alloc(int n) {
            int r = (size + 7) / 8 * 8;              // 8-byte alignment
            if (r + n > buf.length) {
                buf = Arrays.copyOf(buf, Math.max(buf.length * 2, r + n));
            }
            size = r + n;
            return r;
        }
        void setBytes(int rel, byte[] b) { System.arraycopy(b, 0, buf, rel, b.length); }
        void setI32(int rel, int v) {
            for (int i = 0; i < 4; i++) buf[rel + i] = (byte) (v >>> (8 * i));
        }
        void setI64(int rel, long v) {
            for (int i = 0; i < 8; i++) buf[rel + i] = (byte) (v >>> (8 * i));
        }
        byte[] build() { return Arrays.copyOf(buf, size); }
    }

    /** Intern a string literal (NUL-terminated) in the data segment. */
    private int internLiteral(byte[] content) {
        String key = new String(content, java.nio.charset.StandardCharsets.ISO_8859_1);
        Integer rel = literals.get(key);
        if (rel != null) return rel;
        rel = dataSeg.alloc(content.length + 1);
        dataSeg.setBytes(rel, content);             // trailing NUL is already zero
        literals.put(key, rel);
        return rel;
    }

    // ------------------------------------------------------------------
    // literal decoding & misc helpers
    // ------------------------------------------------------------------

    /** Decode a C string literal (with quotes and escapes) to bytes. */
    static byte[] decodeString(String raw) {
        String s = raw.substring(1, raw.length() - 1);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\') {
                out.write(c & 0xFF);
                continue;
            }
            i++;
            if (i >= s.length()) break;
            char e = s.charAt(i);
            switch (e) {
                case 'n': out.write('\n'); break;
                case 't': out.write('\t'); break;
                case 'r': out.write('\r'); break;
                case '0': case '1': case '2': case '3':
                case '4': case '5': case '6': case '7': {
                    int v = e - '0';
                    int digits = 1;
                    while (digits < 3 && i + 1 < s.length()
                            && s.charAt(i + 1) >= '0' && s.charAt(i + 1) <= '7') {
                        v = v * 8 + (s.charAt(++i) - '0');
                        digits++;
                    }
                    out.write(v & 0xFF);
                    break;
                }
                case 'x': {
                    i++;
                    int v = 0;
                    while (i < s.length() && isHex(s.charAt(i))) {
                        v = v * 16 + hexVal(s.charAt(i++));
                    }
                    out.write(v & 0xFF);
                    i--;
                    break;
                }
                case 'a': out.write(7); break;
                case 'b': out.write(8); break;
                case 'f': out.write(12); break;
                case 'v': out.write(11); break;
                default: out.write(e & 0xFF); break;
            }
        }
        return out.toByteArray();
    }

    /** Decode a C char literal (with quotes and escapes) to its value. */
    static int decodeChar(String raw) {
        String s = raw.substring(1, raw.length() - 1);
        if (s.isEmpty()) throw err("empty character constant");
        if (s.length() > 1 && s.charAt(0) != '\\') {
            throw err("multi-character constants are not supported");
        }
        byte[] decoded = decodeString("'" + s + "'");
        if (decoded.length == 0) throw err("empty character constant");
        return decoded[0] & 0xFF;
    }

    private static boolean isHex(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }
    private static int hexVal(char c) {
        if (c <= '9') return c - '0';
        return (c | 32) - 'a' + 10;
    }

    /** Parse an integer constant (decimal / octal / hexadecimal, with suffix). */
    static int parseIntConst(String text) {
        String s = text;
        while (!s.isEmpty() && "uUlL".indexOf(s.charAt(s.length() - 1)) >= 0) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.startsWith("0x") || s.startsWith("0X")) {
            return Integer.parseUnsignedInt(s.substring(2), 16);
        }
        if (s.length() > 1 && s.charAt(0) == '0') {
            for (int i = 1; i < s.length(); i++) {
                if (s.charAt(i) < '0' || s.charAt(i) > '7') {
                    throw err("malformed octal constant: " + text);
                }
            }
            return Integer.parseUnsignedInt(s.substring(1), 8);
        }
        return Integer.parseUnsignedInt(s);
    }

    private static String firstToken(ParseTree t) {
        if (t == null || t.getChildCount() == 0) return null;
        ParseTree c = t.getChild(0);
        return (c instanceof TerminalNode) ? ((TerminalNode) c).getSymbol().getText() : null;
    }

    private String newLabel() {
        return "L" + (++labelCount);
    }

    /** Evaluate any expression context; returns its type. */
    private Type evalAny(ParseTree t) {
        if (t instanceof CParser.ExpressionContext)      return evalExpression((CParser.ExpressionContext) t);
        if (t instanceof CParser.AssignExprContext)      return evalAssign((CParser.AssignExprContext) t);
        if (t instanceof CParser.ConditionalContext)     return evalConditional((CParser.ConditionalContext) t);
        if (t instanceof CParser.LogicOrExprContext)     return evalLogicOr((CParser.LogicOrExprContext) t);
        if (t instanceof CParser.LogicAndExprContext)    return evalLogicAnd((CParser.LogicAndExprContext) t);
        if (t instanceof CParser.BOrExprContext)         return evalBOr((CParser.BOrExprContext) t);
        if (t instanceof CParser.BXorExprContext)        return evalBXor((CParser.BXorExprContext) t);
        if (t instanceof CParser.BAndExprContext)        return evalBAnd((CParser.BAndExprContext) t);
        if (t instanceof CParser.EqualityExprContext)    return evalEquality((CParser.EqualityExprContext) t);
        if (t instanceof CParser.RelationalExprContext)  return evalRelational((CParser.RelationalExprContext) t);
        if (t instanceof CParser.ShiftExprContext)       return evalShift((CParser.ShiftExprContext) t);
        if (t instanceof CParser.AdditiveExprContext)    return evalAdditive((CParser.AdditiveExprContext) t);
        if (t instanceof CParser.MultiplicativeExprContext)
            return evalMultiplicative((CParser.MultiplicativeExprContext) t);
        if (t instanceof CParser.UnaryExprContext)       return evalUnary((CParser.UnaryExprContext) t);
        if (t instanceof CParser.CastExprContext)        return evalCast((CParser.CastExprContext) t);
        if (t instanceof CParser.PostfixExprContext)     return evalPostfix((CParser.PostfixExprContext) t);
        if (t instanceof CParser.PrimaryExprContext)     return evalPrimary((CParser.PrimaryExprContext) t);
        throw err("internal: cannot evaluate " + t.getClass().getSimpleName());
    }

    /**
     * If `t` is a pure string-literal expression (only parentheses/operators
     * wrappers with a single child down to a primary), return the raw STRING
     * token text; otherwise null.
     */
    private static String stringLitOf(ParseTree t) {
        ParseTree c = t;
        while (c != null && !(c instanceof CParser.PrimaryExprContext) && c.getChildCount() == 1) {
            c = c.getChild(0);
        }
        if (c instanceof CParser.PrimaryExprContext) {
            CParser.PrimaryExprContext p = (CParser.PrimaryExprContext) c;
            if (p.STRING() != null) return p.STRING().getText();
        }
        return null;
    }

    private static RuntimeException err(String msg) {
        return new RuntimeException("cmini: " + msg);
    }
}