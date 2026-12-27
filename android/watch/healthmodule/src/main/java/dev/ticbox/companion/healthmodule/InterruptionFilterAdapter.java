package dev.ticbox.companion.healthmodule;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.List;
import static dev.ticbox.companion.healthmodule.OemAlertAdapter.*;

/**
 * Verified refsysui 150 only. Replace one entry in the processor's cached list.
 * The receiver still updates the original filter, including its volatile DND value.
 * Every other filter and the processor's group, replay and rate checks stay in place.
 */
final class InterruptionFilterAdapter {
    private final AlertPolicy policy;
    private final OemAlertAdapter alerts;
    private final Field state;
    private final Method category, evaluate;
    private final Object original, allowed;
    // The ringtone and motor can load on different threads. Bind the choice to the exact
    // stream item, not to the most recent notification or an app's current DND setting.
    private final Decision[] recent = new Decision[32];
    private int cursor;

    InterruptionFilterAdapter(Object component, OemAlertAdapter alerts, AlertPolicy policy,
            Class<?> itemType, Class<?> dataType) throws ReflectiveOperationException {
        this.alerts = alerts;
        this.policy = policy;
        ClassLoader classes = component.getClass().getClassLoader();
        Object backend = provider(component, "k0", "v4.y");
        Object processor = uniqueField(backend.getClass(), classes.loadClass("w4.f")).get(backend);
        Object lazy = uniqueField(processor.getClass(), classes.loadClass("vc.a")).get(processor);
        if (!lazy.getClass().getName().equals("gd.a")) throw new NoSuchFieldException();
        Method get = method(lazy.getClass(), "get", Object.class);
        Object cached = call(get, lazy);
        Class<?> listType = classes.loadClass("com.google.common.collect.g0");
        if (!listType.isInstance(cached) || !(cached instanceof List)) throw new NoSuchFieldException();
        Object[] filters = ((List<?>) cached).toArray();
        String[] profile = {"n4.v", "n4.u", "n4.j", "n4.d", "n4.x", "n4.b", "n4.f", "n4.h"};
        if (filters.length != profile.length) throw new NoSuchFieldException();
        for (int i = 0; i < profile.length; i++)
            if (!filters[i].getClass().getName().equals(profile[i])) throw new NoSuchFieldException();
        original = filters[2];
        state = original.getClass().getDeclaredField("l");
        state.setAccessible(true);
        if (state.getType() != int.class || !Modifier.isVolatile(state.getModifiers())) throw new NoSuchFieldException();
        Class<?> contract = classes.loadClass("n4.a"), result = classes.loadClass("n4.m");
        category = method(dataType, "Z1", String.class);
        evaluate = method(contract, "s1", result, itemType);
        allowed = call(method(result, "b", result), null);
        if (allowed == null || (Boolean) call(method(result, "d", boolean.class), allowed))
            throw new NoSuchMethodException();
        filters[2] = Proxy.newProxyInstance(classes, new Class<?>[]{contract}, this::invoke);
        Class<?>[] args = new Class<?>[filters.length];
        Arrays.fill(args, Object.class);
        Object replacement = call(method(listType, "a0", listType, args), null, filters);
        Field cache = lazy.getClass().getDeclaredField("b");
        cache.setAccessible(true);
        if (!Modifier.isVolatile(cache.getModifiers()) || cache.get(lazy) != cached)
            throw new NoSuchFieldException();
        synchronized (lazy) {
            if (cache.get(lazy) != cached) throw new NoSuchFieldException();
            cache.set(lazy, replacement);
            try {
                if (call(get, lazy) != replacement) throw new IllegalAccessException();
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                cache.set(lazy, cached);
                throw failure;
            }
        }
    }

    private Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        if (method.getDeclaringClass() == Object.class) return objectMethod(proxy, method, args);
        Object normal = delegate(method, original, args);
        if (!evaluate.equals(method) || !policy.hasDndRules()) return normal;
        try {
            int filter = state.getInt(original);
            // Android ALL and UNKNOWN never activate exceptions.
            if (filter != 2 && filter != 3 && filter != 4) return normal;
            Object item = args[0];
            int bits = alerts.requestedDndBits(item);
            if (bits < 0) return normal;
            Object kind = call(category, alerts.model(item));
            if ("call".equals(kind) || "alarm".equals(kind)) return normal;
            remember(item, bits);
            return bits == 0 ? normal : allowed;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError invalid) {
            policy.filterReady(false);
            return normal;
        }
    }

    private synchronized void remember(Object item, int bits) {
        recent[cursor] = new Decision(item, bits);
        cursor = (cursor + 1) % recent.length;
    }

    int decision(Object item, String source) {
        if (!policy.hasDndRules()) return -1;
        try {
            int filter = state.getInt(original);
            if (filter != 2 && filter != 3 && filter != 4) return -1;
        } catch (IllegalAccessException invalid) {
            policy.filterReady(false);
            return -1;
        }
        synchronized (this) {
            for (int i = 1; i <= recent.length; i++) {
                Decision old = recent[(cursor + recent.length - i) % recent.length];
                if (old == null) break;
                if (old.get() == item) return old.bits & Math.max(0, policy.dndBits(source));
            }
        }
        return -1;
    }

    private static final class Decision extends WeakReference<Object> {
        final int bits;
        Decision(Object item, int bits) { super(item); this.bits = bits; }
    }
}
