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
    public void movEaxEdx()      { bytes(0x89, 0xD0); }        // mov eax, edx

    public void cmpEaxEcx()      { bytes(0x39, 0xC8); }        // cmp eax, ecx
    public void testEaxEax()     { bytes(0x85, 0xC0); }        // test eax, eax
    public void movzxEaxAl()     { bytes(0x0F, 0xB6, 0xC0); }  // movzx eax, al

    /** setcc al ; opcode given (0x90+cond) */
    public void setcc(int opcode) { bytes(0x0F, opcode, 0xC0); }

    public void negEax()         { bytes(0xF7, 0xD8); }        // neg eax
    public void xorEaxEax()      { bytes(0x31, 0xC0); }        // xor eax, eax

    /** jmp rel32 to label */
    public void jmp(String label) { b(0xE9); rel32(label); }
    /** jcc rel32 to label; opcode is the low byte (0x80+cond) */
    public void jcc(int opcode, String label) { bytes(0x0F, opcode); rel32(label); }
    /** call rel32 to label */
    public void call(String label) { b(0xE8); rel32(label); }
}