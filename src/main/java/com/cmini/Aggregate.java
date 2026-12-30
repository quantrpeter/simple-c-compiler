package com.cmini;

import java.util.ArrayList;
import java.util.List;

/**
 * Layout of a struct or union: its members (name, type, byte offset),
 * total size and alignment. Computed by the semantic pass.
 */
public class Aggregate {

    public static class Member {
        final String name;
        final Type type;
        int offset;

        Member(String name, Type type) {
            this.name = name;
            this.type = type;
        }
    }

    public final String name;          // struct/union tag (may be "")
    public final boolean isUnion;
    public final List<Member> members = new ArrayList<>();
    public int size;                   // total bytes
    public int alignment;
    public boolean laidOut;            // true once members have been laid out

    Aggregate(String name, boolean isUnion) {
        this.name = name;
        this.isUnion = isUnion;
    }

    /** Alignment required by a type (bytes; powers of two). */
    public static int alignOf(Type t) {
        switch (t.kind) {
            case POINTER: return 8;
            case INT:
            case LONG:
            case ENUM:  return 4;
            case SHORT:           return 2;
            case CHAR:            return 1;
            case ARRAY: return alignOf(t.elem);
            case STRUCT:
            case UNION: return t.agg.alignment;
            default:    return 1;
        }
    }

    /** Lay out members in declaration order with natural alignment. */
    public void layout() {
        laidOut = true;
        int off = 0;
        int maxAlign = 1;
        if (isUnion) {
            size = 0;
        }
        for (Member m : members) {
            int a = alignOf(m.type);
            maxAlign = Math.max(maxAlign, a);
            if (!isUnion) {
                off = (off + a - 1) / a * a;       // align offset
                m.offset = off;
                off += m.type.size;
            } else {
                m.offset = 0;
                size = Math.max(size, m.type.size);
            }
        }
        if (!isUnion) {
            size = (off + maxAlign - 1) / maxAlign * maxAlign;
        }
        size = Math.max(size, 1);
        alignment = Math.max(maxAlign, 1);
    }

    public Member find(String name) {
        for (Member m : members) if (m.name.equals(name)) return m;
        return null;
    }
}