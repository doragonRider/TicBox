package com.google.common.collect;

/** Test-only immutable-list interface expected by the profile. */
public final class g0 extends java.util.AbstractList<Object> {
    private final Object[] values;
    private g0(Object... values) { this.values = values; }
    public static g0 a0(Object a, Object b, Object c, Object d, Object e, Object f, Object g, Object h) {
        return new g0(a, b, c, d, e, f, g, h);
    }
    public Object get(int i) { return values[i]; }
    public int size() { return values.length; }
}
