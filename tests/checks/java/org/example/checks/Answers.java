// Copyright 2026 The android-windows-engine authors
// SPDX-License-Identifier: Apache-2.0
package org.example.checks;

import android.content.Context;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collection;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;

/**
 * What every service of the phone answers to the questions that need nothing told: a line for each.  The same is
 * asked in Google's emulator, and what differs without a reason is a mistake here that some app will meet.
 */
final class Answers {
    private static final String QUESTION = "(get|is|has|can|are|should|supports|semGet|list|query|check)([A-Z].*|)";
    private int mCount;

    static String tell(Context context) throws Exception {
        Answers all = new Answers();
        TreeMap<String, String> names = new TreeMap<>();
        for (Field field : Context.class.getFields()) {
            if (field.getName().endsWith("_SERVICE") && field.getType() == String.class) names.put((String) field.get(null), field.getName());
        }
        for (String name : names.keySet()) {
            Object service;
            try {
                service = context.getSystemService(name);
            } catch (RuntimeException e) {
                all.say(name, "throws " + e.getClass().getName());
                continue;
            }
            if (service == null) all.say(name, "there is none"); else all.ask(name, service, service.getClass());
        }
        all.ask("packages", context.getPackageManager(), android.content.pm.PackageManager.class);
        all.ask("context", context, Context.class);
        all.ask("configuration", context.getResources().getConfiguration(), android.content.res.Configuration.class);
        all.ask("display", context.getSystemService(android.hardware.display.DisplayManager.class).getDisplay(0), android.view.Display.class);
        for (Class<?> type : new Class<?>[] {android.os.Environment.class, android.os.Process.class, android.os.Build.class,
                android.os.UserHandle.class, android.app.ActivityManager.class, android.webkit.WebView.class, android.os.StrictMode.class}) {
            all.ask(type.getSimpleName(), null, type);
        }
        for (Class<?> type : new Class<?>[] {android.os.Build.class, android.os.Build.VERSION.class, android.content.res.Configuration.class,
                android.util.DisplayMetrics.class}) {
            Object of = type == android.content.res.Configuration.class ? context.getResources().getConfiguration()
                    : type == android.util.DisplayMetrics.class ? context.getResources().getDisplayMetrics() : null;
            for (Field field : type.getFields()) {
                boolean fixed = Modifier.isStatic(field.getModifiers());
                if (fixed == (of == null)) all.say(type.getSimpleName() + "." + field.getName(), shown(field.get(of)));
            }
        }
        TreeSet<String> features = new TreeSet<>();
        for (android.content.pm.FeatureInfo one : context.getPackageManager().getSystemAvailableFeatures()) features.add(one.name + " " + one.version);
        for (String one : features) all.say("feature", one);
        return all.mCount + " answers";
    }

    private void say(String who, String what) {
        mCount++;
        System.out.println("ANSWER " + who + " = " + what.replace('\n', ' ').substring(0, Math.min(200, what.length())));
    }

    private void ask(String name, Object service, Class<?> type) throws InterruptedException {
        TreeMap<String, Method> questions = new TreeMap<>();
        for (Method method : type.getMethods()) {
            if (method.getParameterCount() != 0 || method.getDeclaringClass() == Object.class || method.getReturnType() == void.class) continue;
            if (Modifier.isStatic(method.getModifiers()) == (service == null) && method.getName().matches(QUESTION)) questions.put(method.getName(), method);
        }
        for (Method method : questions.values()) {
            AtomicReference<String> answer = new AtomicReference<>("no answer in 3 s");
            Thread thread = new Thread(() -> answer.set(call(method, service)), "asks");
            thread.start();
            thread.join(3000);
            say(name + "." + method.getName(), answer.get());
        }
    }

    private static String call(Method method, Object service) {
        try {
            return shown(method.invoke(service));
        } catch (InvocationTargetException e) {
            return "throws " + e.getCause().getClass().getName();
        } catch (Throwable e) {
            return "cannot be asked: " + e.getClass().getName();
        }
    }

    private static String shown(Object value) {
        if (value == null) return "null";
        Class<?> type = value.getClass();
        if (value instanceof String || value instanceof Number || value instanceof Boolean || type.isEnum()) return value.toString();
        if (type.isArray()) {
            int size = java.lang.reflect.Array.getLength(value);
            StringBuilder all = new StringBuilder(type.getComponentType().getSimpleName() + "[" + size + "]");
            for (int i = 0; i < Math.min(size, 6); i++) all.append(' ').append(shown(java.lang.reflect.Array.get(value, i)));
            return all.toString();
        }
        if (value instanceof Collection) return "a collection of " + ((Collection<?>) value).size();
        if (value instanceof Map) return "a map of " + ((Map<?, ?>) value).size();
        try {
            // (What does not say what it is has only a number that is another one each time.)
            if (type.getMethod("toString").getDeclaringClass() == Object.class) return "a " + type.getName();
        } catch (NoSuchMethodException e) {
            return "a " + type.getName();
        }
        return Arrays.asList(value).toString().replaceAll("@[0-9a-f]{4,}", "@");
    }
}
