package gd;

/** Stand-in for the cached value of a lazy provider. */
public final class a implements vc.a<Object> {
    private volatile Object b;
    public a(Object initial) { b = initial; }
    public Object get() { return b; }
}
