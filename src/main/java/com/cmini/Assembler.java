package com.cmini;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A tiny growable byte buffer with label support, used to emit raw
 * x86-64 machine code. Jump/call targets that are not yet known are
 * recorded as "patches" and fixed up once the label is defined.
 */
public class Assembler {

    private byte[] data = new byte[4096];
    private int size = 0;

    private final Map<String, Integer> labels = new HashMap<>();
    private final List<Patch> patches = new ArrayList<>();

    private static class Patch {
        final int pos;      // index of the 4-byte rel32 field
        final String label; // target label

        Patch(int pos, String label) {
            this.pos = pos;
            this.label = label;
        }
    }

    // ---- raw emit ----

    private void ensure(int n) {
        if (size + n > data.length) {
            data = Arrays.copyOf(data, Math.max(data.length * 2, size + n));
        }
    }

    public void b(int v) {
        ensure(1);
        data[size++] = (byte) v;
    }

    public void bytes(int... vals) {
        ensure(vals.length);
        for (int v : vals) data[size++] = (byte) v;
    }

    /** little-endian 32-bit immediate */
    public void i32(int v) {
        ensure(4);
        data[size++] = (byte) v;
        data[size++] = (byte) (v >> 8);
        data[size++] = (byte) (v >> 16);
        data[size++] = (byte) (v >> 24);
    }

    /** little-endian 64-bit immediate */
    public void i64(long v) {
        ensure(8);
        for (int i = 0; i < 8; i++) data[size++] = (byte) (v >> (8 * i));
    }

    public int pos() {
        return size;
    }

    // ---- labels / jumps ----

    public void defineLabel(String name) {
        labels.put(name, size);
    }

    public boolean hasLabel(String name) {
        return labels.containsKey(name);
    }

    public int labelAddress(String name) {
        Integer a = labels.get(name);
        if (a == null) throw new IllegalStateException("unknown label: " + name);
        return a;
    }

    /** Emit a rel32 placeholder and remember to patch it once `label` is defined. */
    public void rel32(String label) {
        patches.add(new Patch(size, label));
        i32(0);
    }

    /** Emit a zeroed 4-byte immediate and return its position for later patching. */
    public int reserveI32() {
        i32(0);
        return pos() - 4;
    }

    /** Overwrite the 4-byte immediate stored at `at`. */
    public void patchI32(int at, int v) {
        data[at]     = (byte) v;
        data[at + 1] = (byte) (v >> 8);
        data[at + 2] = (byte) (v >> 16);
        data[at + 3] = (byte) (v >> 24);
    }

    /** Emit "sub rsp, ???" with the immediate left open; returns the patch position. */
    public int subRspReserve() {
        bytes(0x48, 0x81, 0xEC);
        return reserveI32();
    }

    /** Resolve all pending patches now that labels may be known. */
    public void resolve() {
        for (Patch p : patches) {
            Integer target = labels.get(p.label);
            if (target == null) {
                throw new IllegalStateException("unresolved label: " + p.label);
            }
            int rel = target - (p.pos + 4);
            data[p.pos]     = (byte) rel;
            data[p.pos + 1] = (byte) (rel >> 8);
            data[p.pos + 2] = (byte) (rel >> 16);
            data[p.pos + 3] = (byte) (rel >> 24);
        }
        patches.clear();
    }

    public byte[] toByteArray() {
        return Arrays.copyOf(data, size);
    }

    // ---- common instruction helpers (x86-64) ----

    public void pushRbp()        { b(0x55); }
    public void popRbp()         { b(0x5D); }
    public void pushRax()        { b(0x50); }
    public void popRax()         { b(0x58); }
    public void ret_()           { b(0xC3); }
    public void leave()          { b(0xC9); }
    public void syscall()        { bytes(0x0F, 0x05); }
    public void cdq()            { b(0x99); }

    public void movEaxImm(int v) { b(0xB8); i32(v); }          // mov eax, imm32
    public void movEdiImm(int v) { b(0xBF); i32(v); }          // mov edi, imm32
    public void movEsiImm(int v) { b(0xBE); i32(v); }          // mov esi, imm32
    public void movEdxImm(int v) { b(0xBA); i32(v); }          // mov edx, imm32

    public void movRbpRsp()      { bytes(0x48, 0x89, 0xE5); }  // mov rbp, rsp
    public void subRspImm32(int v) { bytes(0x48, 0x81, 0xEC); i32(v); }

    /** mov [rbp+disp32], eax */
    public void storeEaxToRbp(int disp) { bytes(0x89, 0x85); i32(disp); }
    /** mov eax, [rbp+disp32] */
    public void loadEaxFromRbp(int disp) { bytes(0x8B, 0x85); i32(disp); }

    /** mov ecx, eax */
    public void movEcxRax()      { bytes(0x89, 0xC1); }
    /** mov eax, ecx */
    public void movEaxEcx()      { bytes(0x89, 0xC8); }

    public void addEaxEcx()      { bytes(0x01, 0xC8); }        // add eax, ecx
    public void subEaxEcx()      { bytes(0x29, 0xC8); }        // sub eax, ecx
    public void imulEaxEcx()     { bytes(0x0F, 0xAF, 0xC1); }  // imul eax, ecx
    public void idivEcx()        { bytes(0xF7, 0xF9); }        // idiv ecx (edx:eax / ecx)
    public void divEcx32()       { bytes(0xF7, 0xF1); }        // div ecx  (unsigned)
    public void movEaxEdx()      { bytes(0x89, 0xD0); }        // mov eax, edx

    public void cmpEaxEcx()      { bytes(0x39, 0xC8); }        // cmp eax, ecx
    public void testEaxEax()     { bytes(0x85, 0xC0); }        // test eax, eax
    public void movzxEaxAl()     { bytes(0x0F, 0xB6, 0xC0); }  // movzx eax, al

    /** setcc al ; opcode given (0x90+cond) */
    public void setcc(int opcode) { bytes(0x0F, opcode, 0xC0); }

    public void negEax()         { bytes(0xF7, 0xD8); }        // neg eax
    public void xorEaxEax()      { bytes(0x31, 0xC0); }        // xor eax, eax

    /** movsx eax, al */
    public void movsxEaxAl()     { bytes(0x0F, 0xBE, 0xC0); }
    /** movzx eax, ax */
    public void movzxEaxAx()     { bytes(0x0F, 0xB7, 0xC0); }
    /** movsx eax, ax */
    public void movsxEaxAx()     { bytes(0x0F, 0xBF, 0xC0); }
    /** movsx rax, eax */
    public void movsxRaxFromEax(){ bytes(0x48, 0x63, 0xC0); }

    /** jmp rel32 to label */
    public void jmp(String label) { b(0xE9); rel32(label); }
    /** jcc rel32 to label; opcode is the low byte (0x80+cond) */
    public void jcc(int opcode, String label) { bytes(0x0F, opcode); rel32(label); }
    /** call rel32 to label */
    public void call(String label) { b(0xE8); rel32(label); }

    // ------------------------------------------------------------------
    // Additional helpers for the C89 code generator
    // ------------------------------------------------------------------

    private static boolean disp8Fits(int disp) { return disp >= -128 && disp <= 127; }

    // ---- [rbp+disp] ----

    public void loadEaxRbp(int d) {
        if (disp8Fits(d)) { b(0x8B); b(0x45); b(d); } else { b(0x8B); b(0x85); i32(d); }
    }
    public void storeEaxRbp(int d) {
        if (disp8Fits(d)) { b(0x89); b(0x45); b(d); } else { b(0x89); b(0x85); i32(d); }
    }
    public void loadRaxRbp(int d) {
        if (disp8Fits(d)) { b(0x48); b(0x8B); b(0x45); b(d); } else { b(0x48); b(0x8B); b(0x85); i32(d); }
    }
    public void storeRaxRbp(int d) {
        if (disp8Fits(d)) { b(0x48); b(0x89); b(0x45); b(d); } else { b(0x48); b(0x89); b(0x85); i32(d); }
    }
    /** movsx eax, byte [rbp+d] */
    public void loadCharSxRbp(int d) {
        if (disp8Fits(d)) { b(0x0F); b(0xBE); b(0x45); b(d); } else { b(0x0F); b(0xBE); b(0x85); i32(d); }
    }
    /** movzx eax, byte [rbp+d] */
    public void loadCharZxRbp(int d) {
        if (disp8Fits(d)) { b(0x0F); b(0xB6); b(0x45); b(d); } else { b(0x0F); b(0xB6); b(0x85); i32(d); }
    }
    /** movsx eax, word [rbp+d] */
    public void loadShortSxRbp(int d) {
        if (disp8Fits(d)) { b(0x0F); b(0xBF); b(0x45); b(d); } else { b(0x0F); b(0xBF); b(0x85); i32(d); }
    }
    /** movzx eax, word [rbp+d] */
    public void loadShortZxRbp(int d) {
        if (disp8Fits(d)) { b(0x0F); b(0xB7); b(0x45); b(d); } else { b(0x0F); b(0xB7); b(0x85); i32(d); }
    }
    /** mov [rbp+d], al */
    public void storeCharRbp(int d) {
        if (disp8Fits(d)) { b(0x88); b(0x45); b(d); } else { b(0x88); b(0x85); i32(d); }
    }
    /** mov [rbp+d], ax */
    public void storeShortRbp(int d) {
        if (disp8Fits(d)) { b(0x66); b(0x89); b(0x45); b(d); } else { b(0x66); b(0x89); b(0x85); i32(d); }
    }

    // ---- [rsp+disp] ----

    public void loadEaxRsp(int d) {
        if (disp8Fits(d)) { b(0x8B); b(0x44); b(0x24); b(d); } else { b(0x8B); b(0x84); b(0x24); i32(d); }
    }
    public void loadRaxRsp(int d) {
        if (disp8Fits(d)) { b(0x48); b(0x8B); b(0x44); b(0x24); b(d); } else { b(0x48); b(0x8B); b(0x84); b(0x24); i32(d); }
    }
    public void addRspImm(int v) { b(0x48); b(0x81); b(0xC4); i32(v); }

    // ---- [rdi] (computed lvalue address) ----

    public void loadEaxRdi()      { b(0x8B); b(0x07); }
    public void loadRaxRdi()      { b(0x48); b(0x8B); b(0x07); }
    public void loadCharSxRdi()   { b(0x0F); b(0xBE); b(0x07); }
    public void loadCharZxRdi()   { b(0x0F); b(0xB6); b(0x07); }
    public void loadShortSxRdi()  { b(0x0F); b(0xBF); b(0x07); }
    public void loadShortZxRdi()  { b(0x0F); b(0xB7); b(0x07); }
    public void storeEaxRdi()     { b(0x89); b(0x07); }
    public void storeRaxRdi()     { b(0x48); b(0x89); b(0x07); }
    public void storeCharRdi()    { b(0x88); b(0x07); }
    public void storeShortRdi()   { b(0x66); b(0x89); b(0x07); }

    // ---- absolute [disp32] (globals / statics / literals) ----
    // Each returns the position of the disp32 field so it can be patched
    // once the data-segment base is known.

    public int loadEaxAbs()     { b(0x8B); b(0x04); b(0x25); return reserveI32(); }
    public int storeEaxAbs()    { b(0x89); b(0x04); b(0x25); return reserveI32(); }
    public int loadRaxAbs()     { b(0x48); b(0x8B); b(0x04); b(0x25); return reserveI32(); }
    public int storeRaxAbs()    { b(0x48); b(0x89); b(0x04); b(0x25); return reserveI32(); }
    public int loadCharSxAbs()  { b(0x0F); b(0xBE); b(0x04); b(0x25); return reserveI32(); }
    public int loadCharZxAbs()  { b(0x0F); b(0xB6); b(0x04); b(0x25); return reserveI32(); }
    public int loadShortSxAbs()  { b(0x0F); b(0xBF); b(0x04); b(0x25); return reserveI32(); }
    public int loadShortZxAbs() { b(0x0F); b(0xB7); b(0x04); b(0x25); return reserveI32(); }
    public int storeCharAbs()   { b(0x88); b(0x04); b(0x25); return reserveI32(); }
    public int storeShortAbs()  { b(0x66); b(0x89); b(0x04); b(0x25); return reserveI32(); }
    /** mov reg32, imm32 with a patchable immediate (returns patch position) */
    public int movEdiImmRes()   { b(0xBF); return reserveI32(); }
    public int movEaxImmRes()   { b(0xB8); return reserveI32(); }
    public int movEsiImmRes()   { b(0xBE); return reserveI32(); }

    // ---- 64-bit register moves / arithmetic ----

    public void movRdiRax()     { b(0x48); b(0x89); b(0xC7); }  // mov rdi, rax
    public void movRaxRdi()     { b(0x48); b(0x89); b(0xF8); }  // mov rax, rdi
    public void movRsiRax()     { b(0x48); b(0x89); b(0xC6); }  // mov rsi, rax
    public void movRcxRax64()   { b(0x48); b(0x89); b(0xC1); }  // mov rcx, rax
    public void movEcxImm(int v){ b(0xB9); i32(v); }            // mov ecx, imm32
    public void pushRdi()       { b(0x57); }
    public void popRdi()        { b(0x5F); }
    public void pushRcx()       { b(0x51); }
    public void popRcx()        { b(0x59); }
    public void pushRdx()       { b(0x52); }
    public void popRdx()        { b(0x5A); }

    public void addRaxRcx()     { b(0x48); b(0x01); b(0xC8); }  // add rax, rcx
    public void addRdiRcx()     { b(0x48); b(0x01); b(0xCF); }  // add rdi, rcx (mod=11!)
    public void subRaxRcx()     { b(0x48); b(0x29); b(0xC8); }  // sub rax, rcx
    public void cmpRaxRcx()     { b(0x48); b(0x39); b(0xC8); }  // cmp rax, rcx
    public void addRaxImm(int v){ b(0x48); b(0x81); b(0xC0); i32(v); } // add rax, imm32
    public void subRaxImm(int v){ b(0x48); b(0x81); b(0xE8); i32(v); }
    /** imul rcx, rcx, imm8 */
    public void imulRcxRcxImm(int v) { b(0x48); b(0x6B); b(0xC9); b(v); }
    /** movsx rcx, eax */
    public void movsxRcxFromEax() { b(0x48); b(0x63); b(0xC8); }
    public void cqo()           { b(0x48); b(0x99); }
    public void idivRcx()       { b(0x48); b(0xF7); b(0xF9); }  // idiv rcx
    public void divRcx()        { b(0x48); b(0xF7); b(0xF1); }  // div rcx
    public void testRaxRax()    { b(0x48); b(0x85); b(0xC0); }
    public void negRax()        { b(0x48); b(0xF7); b(0xD8); }

    // ---- 32-bit ops ----

    public void shlEaxCl()      { b(0xD3); b(0xE0); }
    public void shrEaxCl()      { b(0xD3); b(0xE8); }
    public void sarEaxCl()      { b(0xD3); b(0xF8); }
    public void andEaxEcx()     { b(0x21); b(0xC8); }
    public void orEaxEcx()      { b(0x09); b(0xC8); }
    public void xorEaxEcx()     { b(0x31); b(0xC8); }
    public void notEax()        { b(0xF7); b(0xD0); }
    public void addEaxImm(int v){ b(0x83); b(0xC0); b(v); }     // add eax, imm8
    public void subEaxImm(int v){ b(0x83); b(0xE8); b(v); }     // sub eax, imm8
    public void cmpEaxImm(int v){ b(0x3D); i32(v); }            // cmp eax, imm32
    public void repMovsb()      { b(0xF3); b(0xA4); }

    // ---- lea ----

    public void leaRaxRbp(int d) {
        if (disp8Fits(d)) { b(0x48); b(0x8D); b(0x45); b(d); } else { b(0x48); b(0x8D); b(0x85); i32(d); }
    }
    public void leaRdiRbp(int d) {
        if (disp8Fits(d)) { b(0x48); b(0x8D); b(0x7D); b(d); } else { b(0x48); b(0x8D); b(0xBD); i32(d); }
    }
}