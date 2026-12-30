package com.cmini;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/**
 * Writes a minimal static ELF64 executable for x86-64 Linux containing a
 * single PT_LOAD segment that holds the generated machine code followed by
 * the data segment (globals, statics, string literals).
 *
 * Layout:
 *   [0]    ELF header      (64 bytes)
 *   [64]   program header  (56 bytes)
 *   [120]  machine code
 *   [...]  data segment
 *
 * The whole file is mapped at `base`, so file offset X lives at vaddr base+X.
 * The segment is RWX: code executes, data is writable at run time.
 */
public class ELFWriter {

    private static final int EH_SIZE = 64;
    private static final int PH_SIZE = 56;
    private static final int CODE_OFFSET = EH_SIZE + PH_SIZE; // 120

    public static void write(OutputStream out, long base, int codeEntryOffset,
                             byte[] code, byte[] data) throws IOException {
        long entry = base + CODE_OFFSET + codeEntryOffset;
        long filesz = CODE_OFFSET + code.length + data.length;

        ByteArrayOutputStream buf = new ByteArrayOutputStream();

        // ---- ELF header ----
        buf.write(0x7F); buf.write('E'); buf.write('L'); buf.write('F');
        buf.write(2);   // EI_CLASS  = ELF64
        buf.write(1);   // EI_DATA   = little endian
        buf.write(1);   // EI_VERSION
        buf.write(0);   // EI_OSABI  = System V
        buf.write(0);   // EI_ABIVERSION
        for (int i = 0; i < 7; i++) buf.write(0); // padding

        writeU16(buf, 2);        // e_type = ET_EXEC
        writeU16(buf, 62);       // e_machine = EM_X86_64
        writeU32(buf, 1);        // e_version
        writeU64(buf, entry);    // e_entry
        writeU64(buf, EH_SIZE);  // e_phoff
        writeU64(buf, 0);        // e_shoff (no section headers)
        writeU32(buf, 0);        // e_flags
        writeU16(buf, EH_SIZE);  // e_ehsize
        writeU16(buf, PH_SIZE);  // e_phentsize
        writeU16(buf, 1);        // e_phnum
        writeU16(buf, 64);       // e_shentsize
        writeU16(buf, 0);        // e_shnum
        writeU16(buf, 0);        // e_shstrndx

        // ---- program header (PT_LOAD) ----
        writeU32(buf, 1);        // p_type = PT_LOAD
        writeU32(buf, 7);        // p_flags = PF_R | PF_W | PF_X
        writeU64(buf, 0);        // p_offset
        writeU64(buf, base);     // p_vaddr
        writeU64(buf, base);     // p_paddr
        writeU64(buf, filesz);   // p_filesz
        writeU64(buf, filesz);   // p_memsz
        writeU64(buf, 0x1000);   // p_align

        // ---- code + data ----
        buf.write(code);
        buf.write(data);

        buf.writeTo(out);
    }

    private static void writeU16(ByteArrayOutputStream b, int v) {
        b.write(v & 0xFF);
        b.write((v >> 8) & 0xFF);
    }

    private static void writeU32(ByteArrayOutputStream b, long v) {
        b.write((int) (v & 0xFF));
        b.write((int) ((v >> 8) & 0xFF));
        b.write((int) ((v >> 16) & 0xFF));
        b.write((int) ((v >> 24) & 0xFF));
    }

    private static void writeU64(ByteArrayOutputStream b, long v) {
        for (int i = 0; i < 8; i++) b.write((int) ((v >> (8 * i)) & 0xFF));
    }
}