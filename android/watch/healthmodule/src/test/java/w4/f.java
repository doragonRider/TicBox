package w4;

/** Contract fixture with sentinel filters on both sides of the DND decision. */
public final class f {
    public final n4.j filter = new n4.j();
    private final vc.a<?> list = new gd.a(com.google.common.collect.g0.a0(
            new n4.v(), new n4.u(), filter, new n4.d(), new n4.x(), new n4.b(), new n4.f(), new n4.h()));
    public boolean allows(q4.k item) {
        for (Object selected : (java.util.List<?>) list.get()) {
            if (((n4.a) selected).s1(item).d()) return false;
        }
        return true;
    }
}
