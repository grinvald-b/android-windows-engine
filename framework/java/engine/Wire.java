// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package engine;

import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.Parcelable;
import android.os.RemoteException;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Calls of an interface of Android that come from another process.  There, Android's own code
 * (IThing.Stub.Proxy, which the AIDL compiler wrote) puts the values in a parcel.  The code that takes
 * them out again needs a class that extends IThing.Stub, and the services here are none
 * (Services.java), so this does the same by the types that the methods have.
 */
final class Wire {
    private static final Map<Class<?>, Method[]> sMethods = new ConcurrentHashMap<>();

    /** The interface of a binder, which may be of this process or of another. */
    static Object side(Class<?> type, IBinder binder) {
        try {
            return Native.method(Class.forName(type.getName() + "$Stub"), "asInterface", IBinder.class).invoke(null, binder);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The methods of an interface by their numbers. */
    private static Method[] methods(Class<?> type) {
        return sMethods.computeIfAbsent(type, t -> {
            try {
                Method[] all = new Method[2048];
                Map<String, Method> names = new java.util.HashMap<>();
                for (Method method : type.getMethods()) names.put(method.getName(), method);
                for (Field field : Class.forName(type.getName() + "$Stub").getDeclaredFields()) {
                    if (!field.getName().startsWith("TRANSACTION_")) continue;
                    field.setAccessible(true);
                    all[field.getInt(null)] = names.get(field.getName().substring(12));
                }
                return all;
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    /** Does what a parcel asks of an object with this interface.  False: there is no such method. */
    static boolean call(Class<?> type, Object side, int code, Parcel in, Parcel out, int flags) throws RemoteException {
        Method[] all = methods(type);
        Method method = code > 0 && code < all.length ? all[code] : null;
        if (method == null) return false;
        Type[] types = method.getGenericParameterTypes();
        Object[] values = new Object[types.length];
        for (int i = 0; i < types.length; i++) values[i] = read(in, types[i]);
        // (A parameter that is only an answer would leave something, or take what is not there.)
        if (in.dataAvail() > 0) throw new IllegalStateException(method + ": " + in.dataAvail() + " bytes too many");
        Object result;
        try {
            result = method.invoke(side, values);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException error) throw error;
            if (cause instanceof RemoteException error) throw error;
            throw new IllegalStateException(cause);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        if ((flags & IBinder.FLAG_ONEWAY) != 0 || out == null) return true;
        out.writeNoException();
        if (method.getReturnType() != void.class) write(out, method.getGenericReturnType(), result);
        return true;
    }

    private static Class<?> plain(Type type) {
        return type instanceof ParameterizedType p ? (Class<?>) p.getRawType() : (Class<?>) type;
    }

    /** What a List holds. */
    private static Class<?> inside(Type type) {
        return type instanceof ParameterizedType p && p.getActualTypeArguments()[0] instanceof Class<?> c ? c : null;
    }

    private static Parcelable.Creator creator(Class<?> type) {
        try {
            return (Parcelable.Creator) type.getField("CREATOR").get(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ClassLoader loader() {
        android.app.Application app = android.app.ActivityThread.currentApplication();
        return app != null ? app.getClassLoader() : Wire.class.getClassLoader();
    }

    private static Object read(Parcel in, Type of) {
        Class<?> type = plain(of);
        if (type == int.class) return in.readInt();
        if (type == long.class) return in.readLong();
        if (type == boolean.class) return in.readInt() != 0;
        if (type == float.class) return in.readFloat();
        if (type == double.class) return in.readDouble();
        if (type == byte.class) return in.readByte();
        if (type == char.class) return (char) in.readInt();
        if (type == String.class) return in.readString();
        if (type == IBinder.class) return in.readStrongBinder();
        if (type == CharSequence.class) {
            return in.readInt() == 0 ? null : android.text.TextUtils.CHAR_SEQUENCE_CREATOR.createFromParcel(in);
        }
        if (IInterface.class.isAssignableFrom(type)) return side(type, in.readStrongBinder());
        if (type == java.io.FileDescriptor.class) return in.readRawFileDescriptor();
        if (Parcelable.class.isAssignableFrom(type)) return in.readInt() == 0 ? null : creator(type).createFromParcel(in);
        if (type == List.class) {
            Class<?> one = inside(of);
            if (one == null) return in.readArrayList(loader());
            if (one == String.class) return in.createStringArrayList();
            if (one == IBinder.class) return in.createBinderArrayList();
            if (Parcelable.class.isAssignableFrom(one)) return in.createTypedArrayList(creator(one));
        }
        if (type == Map.class) return in.readHashMap(loader());
        if (type.isArray()) {
            Class<?> one = type.getComponentType();
            if (one == int.class) return in.createIntArray();
            if (one == long.class) return in.createLongArray();
            if (one == byte.class) return in.createByteArray();
            if (one == boolean.class) return in.createBooleanArray();
            if (one == float.class) return in.createFloatArray();
            if (one == String.class) return in.createStringArray();
            if (one == IBinder.class) return in.createBinderArray();
            if (Parcelable.class.isAssignableFrom(one)) return in.createTypedArray(creator(one));
        }
        throw new IllegalStateException("cannot read " + of);
    }

    private static void write(Parcel out, Type of, Object value) {
        Class<?> type = plain(of);
        final int answer = Parcelable.PARCELABLE_WRITE_RETURN_VALUE;
        if (type == int.class) out.writeInt((Integer) value);
        else if (type == long.class) out.writeLong((Long) value);
        else if (type == boolean.class) out.writeInt((Boolean) value ? 1 : 0);
        else if (type == float.class) out.writeFloat((Float) value);
        else if (type == double.class) out.writeDouble((Double) value);
        else if (type == byte.class) out.writeByte((Byte) value);
        else if (type == char.class) out.writeInt((Character) value);
        else if (type == String.class) out.writeString((String) value);
        else if (type == IBinder.class) out.writeStrongBinder((IBinder) value);
        else if (type == CharSequence.class) {
            out.writeInt(value == null ? 0 : 1);
            if (value != null) android.text.TextUtils.writeToParcel((CharSequence) value, out, answer);
        } else if (IInterface.class.isAssignableFrom(type)) {
            out.writeStrongBinder(value == null ? null : ((IInterface) value).asBinder());
        } else if (Parcelable.class.isAssignableFrom(type)) {
            out.writeTypedObject((Parcelable) value, answer);
        } else if (type == List.class) {
            Class<?> one = inside(of);
            if (one == null) out.writeList((List) value);
            else if (one == String.class) out.writeStringList((List<String>) value);
            else if (one == IBinder.class) out.writeBinderList((List<IBinder>) value);
            else if (Parcelable.class.isAssignableFrom(one)) writeAll(out, (List<?>) value, answer);
            else throw new IllegalStateException("cannot write " + of);
        } else if (type == Map.class) out.writeMap((Map) value);
        else if (type == int[].class) out.writeIntArray((int[]) value);
        else if (type == long[].class) out.writeLongArray((long[]) value);
        else if (type == byte[].class) out.writeByteArray((byte[]) value);
        else if (type == boolean[].class) out.writeBooleanArray((boolean[]) value);
        else if (type == String[].class) out.writeStringArray((String[]) value);
        else if (type.isArray() && Parcelable.class.isAssignableFrom(type.getComponentType())) {
            out.writeTypedArray((Parcelable[]) value, answer);
        } else {
            throw new IllegalStateException("cannot write " + of);
        }
    }

    /** As Parcel.writeTypedList. */
    private static void writeAll(Parcel out, List<?> list, int flags) {
        out.writeInt(list == null ? -1 : list.size());
        if (list == null) return;
        for (Object one : list) out.writeTypedObject((Parcelable) one, flags);
    }

    private Wire() {}
}
