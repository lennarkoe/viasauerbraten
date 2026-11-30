package dev.viasauerbraten.proxy;

import dev.viasauerbraten.sauer.SauerListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Forwards every SauerListener callback to all registered listeners, in registration order. */
public final class ListenerFanout {
    private static final Logger LOG = LoggerFactory.getLogger(ListenerFanout.class);
    private final List<SauerListener> listeners = new CopyOnWriteArrayList<>();
    private final SauerListener proxy;

    public ListenerFanout() {
        proxy = (SauerListener) Proxy.newProxyInstance(SauerListener.class.getClassLoader(),
                new Class<?>[]{SauerListener.class}, (p, m, args) -> {
                    if (m.getDeclaringClass() == Object.class) return objectMethod(m, args);
                    for (SauerListener l : listeners) {
                        try {
                            m.invoke(l, args);
                        } catch (InvocationTargetException e) {
                            LOG.error("listener {} failed in {}", l.getClass().getSimpleName(), m.getName(), e.getCause());
                        }
                    }
                    return null;
                });
    }

    private Object objectMethod(Method m, Object[] args) {
        return switch (m.getName()) {
            case "hashCode" -> System.identityHashCode(this);
            case "equals" -> args[0] == proxy;
            default -> "ListenerFanout" + listeners;
        };
    }

    public void add(SauerListener l) { listeners.add(l); }
    public SauerListener listener() { return proxy; }
}
