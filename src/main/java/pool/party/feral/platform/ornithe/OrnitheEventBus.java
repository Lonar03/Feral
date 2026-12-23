package pool.party.feral.platform.ornithe;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import pool.party.feral.module.ModuleManager;

public final class OrnitheEventBus {
    private volatile DispatchTable table = new DispatchTable(Collections.emptyList());

    public synchronized void register(Object target) {
        for (Listener listener : this.table.all) {
            if (listener.target == target) {
                return;
            }
        }

        List<Listener> updated = new ArrayList<>(this.table.all);

        for (Method method : target.getClass().getMethods()) {
            ForgeEvents.SubscribeEvent subscription = method.getAnnotation(ForgeEvents.SubscribeEvent.class);
            if (subscription != null && !method.isBridge()) {
                if (method.getParameterCount() != 1
                        || !ForgeEvents.Event.class.isAssignableFrom(method.getParameterTypes()[0])) {
                    throw new IllegalArgumentException("Invalid event listener: " + method);
                }

                method.setAccessible(true);
                updated.add(new OrnitheEventBus.Listener(target, method, subscription));
            }
        }

        updated.sort(Comparator.comparing(listenerx -> listenerx.subscription.priority()));
        this.table = new DispatchTable(updated);
    }

    public synchronized void unregister(Object target) {
        List<Listener> updated = new ArrayList<>(this.table.all);
        if (updated.removeIf(listener -> listener.target == target)) {
            this.table = new DispatchTable(updated);
        }
    }

    public boolean post(ForgeEvents.Event event) {
        for (Listener listener : this.table.listenersFor(event.getClass())) {
            if (!event.isCanceled() || listener.subscription.receiveCanceled()) {
                listener.invoke(event);
            }
        }

        return event.isCanceled();
    }

    // Keep the cache with its registration snapshot. A concurrent post can finish on the
    // old snapshot without publishing stale listeners into the new one.
    private static final class DispatchTable {
        private final List<Listener> all;
        private final ConcurrentHashMap<Class<?>, Listener[]> byEvent = new ConcurrentHashMap<>();

        private DispatchTable(List<Listener> all) {
            this.all = all;
        }

        private Listener[] listenersFor(Class<?> type) {
            Listener[] cached = this.byEvent.get(type);
            return cached != null ? cached : this.byEvent.computeIfAbsent(type, this::matchingListeners);
        }

        private Listener[] matchingListeners(Class<?> type) {
            List<Listener> matches = new ArrayList<>();
            for (Listener listener : this.all) {
                if (listener.eventType.isAssignableFrom(type)) {
                    matches.add(listener);
                }
            }
            return matches.toArray(new Listener[matches.size()]);
        }
    }

    private static final class Listener {
        private final Object target;
        private final Method method;
        private final Class<?> eventType;
        private final ForgeEvents.SubscribeEvent subscription;
        private final BooleanSupplier paused;

        private Listener(Object target, Method method, ForgeEvents.SubscribeEvent subscription) {
            this.target = target;
            this.method = method;
            this.eventType = method.getParameterTypes()[0];
            this.subscription = subscription;
            this.paused = ModuleManager.pauseCondition(target, eventType);
        }

        private void invoke(ForgeEvents.Event event) {
            if (paused != null && paused.getAsBoolean()) return;
            try {
                this.method.invoke(this.target, event);
            } catch (IllegalAccessException exception) {
                throw new IllegalStateException("Could not dispatch " + this.method, exception);
            } catch (InvocationTargetException exception) {
                Throwable cause = exception.getCause();
                if (cause instanceof RuntimeException) {
                    throw (RuntimeException) cause;
                } else if (cause instanceof Error) {
                    throw (Error) cause;
                } else {
                    throw new IllegalStateException("Event listener failed: " + this.method, cause);
                }
            }
        }
    }
}
