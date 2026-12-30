package com.cmini;

/**
 * A small C type model: enough for code generation (size, signedness, and
 * the links needed for pointer arithmetic, array indexing and member access).
 */
public class Type {
    public enum Kind { VOID, CHAR, SHORT, INT, LONG, POINTER, ARRAY, STRUCT, UNION, ENUM, FUNCTION }

    public final Kind kind;
    public boolean uns;          // unsigned
    public final int size;       // bytes
    public Type elem;            // pointee (POINTER) / element (ARRAY)
    public int arrLen;           // ARRAY length (-1 = unknown)
    public Aggregate agg;        // STRUCT / UNION layout
    public Type ret;             // FUNCTION result

    Type(Kind k, int sz) { kind = k; size = sz; arrLen = -1; }

    static Type of(Kind k, int sz, boolean u) { Type t = new Type(k, sz); t.uns = u; return t; }

    public static final Type VOID = new Type(Kind.VOID, 0);
    public static final Type CHAR = of(Kind.CHAR, 1, false);
    public static final Type UCHAR = of(Kind.CHAR, 1, true);
    public static final Type SHORT = of(Kind.SHORT, 2, false);
    public static final Type USHORT = of(Kind.SHORT, 2, true);
    public static final Type INT = of(Kind.INT, 4, false);
    public static final Type UINT = of(Kind.INT, 4, true);
    public static final Type LONG = of(Kind.LONG, 4, false);
    public static final Type ULONG = of(Kind.LONG, 4, true);

    public static Type ptr(Type e) { Type t = new Type(Kind.POINTER, 8); t.elem = e; return t; }

    public static Type arr(Type e, int n) {
        Type t = new Type(Kind.ARRAY, n < 0 ? 0 : e.size * n); t.elem = e; t.arrLen = n; return t;
    }

    public boolean isPtr() { return kind == Kind.POINTER; }
    public boolean isAgg() { return kind == Kind.STRUCT || kind == Kind.UNION; }
    public boolean isScalar() {
        return kind == Kind.CHAR || kind == Kind.SHORT || kind == Kind.INT
                || kind == Kind.LONG || kind == Kind.ENUM || kind == Kind.POINTER;
    }

    /** C integer promotion: anything narrower than int becomes int. */
    public Type promote() {
        if (kind == Kind.CHAR || kind == Kind.SHORT) return INT;
        return this;
    }

    public String str() {
        switch (kind) {
            case VOID: return "void";
            case CHAR: return uns ? "unsigned char" : "char";
            case SHORT: return uns ? "unsigned short" : "short";
            case INT: return uns ? "unsigned int" : "int";
            case LONG: return uns ? "unsigned long" : "long";
            case ENUM: return "enum";
            case STRUCT: return "struct " + agg.name;
            case UNION: return "union " + agg.name;
            case POINTER: return elem.str() + "*";
            case ARRAY: return elem.str() + "[" + arrLen + "]";
            case FUNCTION: return ret.str() + "(...)";
        }
        return "?";
    }
}