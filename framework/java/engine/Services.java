// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.content.pm.ParceledListSlice;
import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.RemoteException;

import java.lang.reflect.Array;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The system services of the phone, inside the process of the app.
 *
 * Each service of Android is an interface.  Here a class with some methods of
 * that interface is enough: a method that it lacks does nothing and returns an
 * empty value, and is written once to the log.
 */
final class Services {
    /** Services that are better missing: code that asks for them can do without. */
    private static final Set<String> sMissing = Set.of("content_capture", "autofill", "graphicsstats",
            "game", "credential", "search_ui", "app_prediction", "ambient_context",
            "content_suggestions");
    private static final Map<String, List<Object>> sWork = new HashMap<>();
    private static final Map<String, IBinder> sBinders = new HashMap<>();
    private static final Map<Class<?>, Object> sInterfaces = new HashMap<>();
    private static final Set<String> sReported = new HashSet<>();

    /** Makes `work` do methods of an interface.  Several objects can share one interface. */
    static void add(String descriptor, Object work) {
        long now = android.os.SystemClock.uptimeMillis();
        if (sLast != 0 && now - sLast > 1000) Main.step("it took " + (now - sLast) + " ms to make " + descriptor);
        sLast = now;
        sWork.computeIfAbsent(descriptor, d -> new ArrayList<>()).add(work);
    }

    private static long sLast;  // when the service before was added

    /** Asked only for the services of sMissing. */
    private static final class Missing {
        Object getService2(String name) {
            return android.os.Service.serviceWithMetadata(new android.os.ServiceWithMetadata());
        }

        Object checkService2(String name) {
            return getService2(name);
        }
    }

    static void install() {
        add("android.os.IServiceManager", new Missing());
        // ServiceManager looks in its cache first, so this one knows everything.
        Native.call(Native.method(java.lang.reflect.Field.class, "set", Object.class, Object.class),
                Native.field(android.os.ServiceManager.class, "sCache"), null, new HashMap<String, IBinder>() {
            @Override public IBinder get(Object name) {
                return binder((String) name);
            }
        });
        Native.call(Native.method(java.lang.reflect.Field.class, "set", Object.class, Object.class),
                Native.field(android.os.ServiceManager.class, "sServiceManager"), null,
                of(android.os.IServiceManager.class));
    }

    static synchronized IBinder binder(String name) {
        if (sMissing.contains(name)) return null;
        return sBinders.computeIfAbsent(name, n -> new Service());
    }

    /** An interface whose methods are done by what add() said. */
    static synchronized <T> T of(Class<T> type) {
        Object result = sInterfaces.get(type);
        if (result == null) {
            Service binder = new Service();
            result = binder.as(type);
            sInterfaces.put(type, result);
        }
        return type.cast(result);
    }

    /** A new object of an interface, with its own work. */
    static <T> T make(Class<T> type, Object work) {
        Service binder = new Service();
        binder.mWork = work;
        return type.cast(binder.as(type));
    }

    private static final class Service extends Binder {
        private final Map<Class<?>, IInterface> mSides = new HashMap<>();
        Object mWork;

        @Override public IInterface queryLocalInterface(String descriptor) {
            try {
                return as(Class.forName(descriptor));
            } catch (ClassNotFoundException e) {
                System.err.println("engine: no interface " + descriptor);
                return null;
            }
        }

        /** Native code asks for it, and takes only the interface that it knows. */
        @Override public synchronized String getInterfaceDescriptor() {
            return mSides.size() == 1 ? mSides.keySet().iterator().next().getName() : super.getInterfaceDescriptor();
        }

        /** Another process of the app calls. */
        @Override protected boolean onTransact(int code, Parcel in, Parcel out, int flags) {
            if (code > LAST_CALL_TRANSACTION) return super.onTransact(code, in, out, flags);
            Map<Class<?>, IInterface> sides;
            synchronized (this) {
                sides = new HashMap<>(mSides);
            }
            for (Map.Entry<Class<?>, IInterface> side : sides.entrySet()) {
                in.setDataPosition(0);
                try {
                    in.enforceInterface(side.getKey().getName());
                } catch (SecurityException e) {
                    if (sides.size() == 1) throw e;
                    continue;  // it means another of them
                }
                sArrived.set(getCallingUid());
                try {
                    if (Wire.call(side.getKey(), side.getValue(), code, in, out, flags)) return true;
                } catch (RemoteException e) {
                    throw e.rethrowAsRuntimeException();
                } finally {
                    sArrived.remove();
                }
            }
            return super.onTransact(code, in, out, flags);
        }

        synchronized IInterface as(Class<?> type) {
            IInterface side = mSides.get(type);
            if (side == null) {
                List<Object> work = mWork != null ? List.of(mWork) : sWork.get(type.getName());
                side = (IInterface) Proxy.newProxyInstance(null, new Class<?>[] {type},
                        new Side(this, type, work));
                mSides.put(type, side);
            }
            return side;
        }
    }

    private static final ThreadLocal<Integer> sArrived = new ThreadLocal<>(), sCaller = new ThreadLocal<>();

    /**
     * The user whose process called the service that this thread works for.  Binder does not know: an
     * app that answers another process may ask the system meanwhile, and on a phone that is a call of
     * its own, but here only a method.
     */
    static int caller() {
        Integer caller = sCaller.get();
        return caller == null ? android.os.Process.myUid() : caller;
    }

    /** Work of which some is done by another app (Accounts.java). */
    interface Elsewhere {
        boolean goes(String question, Object[] values);
        Object go(Method question, Object[] values) throws Throwable;
    }

    /** The step "shapes": whether all work has the shape that this Android asks for.  One that has not is never called, and nothing says so. */
    static void shapes() {
        for (Map.Entry<String, List<Object>> service : new java.util.TreeMap<>(sWork).entrySet()) {
            Class<?> type;
            try {
                type = Class.forName(service.getKey());
            } catch (ClassNotFoundException e) {
                System.out.println("SHAPE no interface " + service.getKey());
                continue;
            }
            for (String wrong : shapes(type, service.getValue())) System.out.println("SHAPE " + wrong);
        }
        System.out.println("SHAPE all of " + sWork.size() + " services");
    }

    /** The methods for which there is work, but none that takes as many values. */
    private static List<String> shapes(Class<?> type, List<Object> all) {
        Map<String, java.util.Set<Integer>> does = new java.util.TreeMap<>();
        for (Object work : all) {
            for (Class<?> c = work.getClass(); c != Object.class; c = c.getSuperclass()) {
                for (Method method : c.getDeclaredMethods()) {
                    int is = method.getModifiers();
                    if (java.lang.reflect.Modifier.isStatic(is) || java.lang.reflect.Modifier.isPrivate(is) || method.isSynthetic()) continue;
                    does.computeIfAbsent(method.getName(), n -> new java.util.TreeSet<>()).add(method.getParameterCount());
                }
            }
        }
        Map<String, String> wrong = new java.util.TreeMap<>();
        for (Method method : type.getMethods()) {
            java.util.Set<Integer> counts = does.get(method.getName());
            if (counts == null || counts.contains(method.getParameterCount())) continue;
            wrong.merge(method.getName(), type.getName() + "." + method.getName() + " takes " + java.util.Arrays.toString(method.getParameterTypes()) + ", and the work for it " + counts,
                    (one, other) -> one);
        }
        return new ArrayList<>(wrong.values());
    }

    private static final java.util.regex.Pattern RIGHT = java.util.regex.Pattern.compile("check\\w*Permission\\w*");

    private static final class Side implements InvocationHandler {
        private final Service mBinder;
        private final Class<?> mType;
        private final Map<String, Method> mMethods = new java.util.concurrent.ConcurrentHashMap<>();
        private final Map<Method, Object> mWorkers = new java.util.concurrent.ConcurrentHashMap<>();
        private final List<Object> mWork;
        private int mAdded;

        Side(Service binder, Class<?> type, List<Object> work) {
            mBinder = binder;
            mType = type;
            mWork = work;
            find(null);
            if (Main.sVerbose && work != null) for (String wrong : shapes(type, work)) System.err.println("engine: other shape: " + wrong);
        }

        /** Android may keep a service from before all of its work was added (as when an app is installed first). */
        private synchronized Method find(String name) {
            Method known = name == null ? null : mMethods.get(name);
            if (known != null) return known;
            List<Object> work = mWork != null ? mWork : sWork.get(mType.getName());
            for (; work != null && mAdded < work.size(); mAdded++) add(work.get(mAdded), work.get(mAdded).getClass());
            return name == null ? null : mMethods.get(name);
        }

        /** The methods of a class, over those of the class that it extends. */
        private void add(Object worker, Class<?> type) {
            if (type == Object.class) return;
            add(worker, type.getSuperclass());
            for (Method method : type.getDeclaredMethods()) {
                if (java.lang.reflect.Modifier.isStatic(method.getModifiers()) || method.isBridge()) continue;
                method.setAccessible(true);
                mWorkers.put(method, worker);
                mMethods.put(method.getName() + '/' + method.getParameterCount(), method);
            }
        }

        @Override public Object invoke(Object proxy, Method method, Object[] values) throws Throwable {
            String name = method.getName();
            int count = method.getParameterCount();
            if (count == 0) {
                if (name.equals("asBinder")) return mBinder;
                if (name.equals("hashCode")) return System.identityHashCode(proxy);
                if (name.equals("toString")) return "engine " + mType.getName();
            }
            if (count == 1 && name.equals("equals")) return proxy == values[0];
            Integer arrived = sArrived.get(), before = sCaller.get();
            if (arrived != null) sArrived.remove();
            sCaller.set(arrived);
            try {
                return answer(method, name, count, values);
            } finally {
                sCaller.set(before);
            }
        }

        private Object answer(Method method, String name, int count, Object[] values) throws Throwable {
            Rights.demand(mType.getName(), name, values);
            Method work = find(name + '/' + count);
            if (work != null && Kin.elsewhere(work)) return Kin.ask(mType, method, values);
            if (work != null && mWorkers.get(work) instanceof Elsewhere other && other.goes(name, values)) return other.go(method, values);
            if (work != null) {
                try {
                    return work.invoke(mWorkers.get(work), values);
                } catch (InvocationTargetException e) {
                    throw e.getCause();
                }
            }
            // The empty value of a number is 0, which is "granted".  What nobody decides is not permitted.
            boolean right = method.getReturnType() == int.class && RIGHT.matcher(name).matches();
            synchronized (sReported) {
                String full = mType.getName() + '.' + name;
                if ((Main.sVerbose || right) && sReported.add(full)) System.err.println("engine: not done: " + full + (right ? ", and so it is refused" : ""));
            }
            if (right) return android.content.pm.PackageManager.PERMISSION_DENIED;
            return empty(method.getReturnType());
        }
    }

    /** Android's class for a long list.  Its modules, as the one for Wi-Fi, have copies of it under other names. */
    private static Object noList(Class<?> type) {
        if (type == ParceledListSlice.class) return new ParceledListSlice(Collections.emptyList());
        try {
            return type.getConstructor(List.class).newInstance(Collections.emptyList());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Object empty(Class<?> type) {
        if (type == void.class) return null;
        if (type.isPrimitive()) return Array.get(Array.newInstance(type, 1), 0);
        if (type.isArray()) return Array.newInstance(type.getComponentType(), 0);
        if (type == List.class) return new ArrayList<>();
        if (type == Map.class) return new HashMap<>();
        if (type == android.os.LocaleList.class) return android.os.LocaleList.getEmptyLocaleList();
        if (type.getSimpleName().equals("ParceledListSlice")) return noList(type);
        if (IInterface.class.isAssignableFrom(type)) return of(type);
        return null;
    }

    private Services() {}
}
