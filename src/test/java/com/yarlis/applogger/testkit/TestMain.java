/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.testkit;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

/**
 * Zero-dependency test runner.
 *
 * <p>Finds every class named {@code *Test} in the directory entries of the class
 * path, runs each {@link Test}-annotated method on a fresh instance with a
 * timeout, prints a report and exits non-zero when anything failed.
 *
 * <pre>
 * java -cp classes:test-classes com.yarlis.applogger.testkit.TestMain [filter…]
 * </pre>
 *
 * A filter is a case-insensitive substring matched against {@code ClassName.method};
 * with several filters a test runs if any of them matches.
 */
public final class TestMain {

    private TestMain() {
    }

    public static void main(String[] args) throws Exception {
        List<String> filters = new ArrayList<>();
        for (String arg : args) {
            filters.add(arg.toLowerCase(Locale.ROOT));
        }

        List<Class<?>> classes = discover();
        if (classes.isEmpty()) {
            System.err.println("No *Test classes found on the class path.");
            System.exit(2);
        }

        int passed = 0;
        int skipped = 0;
        List<String> failures = new ArrayList<>();
        long started = System.nanoTime();

        ExecutorService pool = Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "test-worker");
            thread.setDaemon(true);
            return thread;
        });

        for (Class<?> type : classes) {
            List<Method> methods = testMethods(type);
            if (methods.isEmpty()) {
                continue;
            }
            boolean headerPrinted = false;
            for (Method method : methods) {
                String id = type.getSimpleName() + "." + method.getName();
                if (!matches(id, filters)) {
                    continue;
                }
                if (!headerPrinted) {
                    System.out.println(type.getName());
                    headerPrinted = true;
                }
                long t0 = System.nanoTime();
                Throwable problem = runOne(pool, type, method);
                long millis = (System.nanoTime() - t0) / 1_000_000;
                Temp.cleanup();
                if (problem == null) {
                    passed++;
                    System.out.printf("  ok    %s (%d ms)%n", method.getName(), millis);
                } else if (problem instanceof Assume.SkipException) {
                    skipped++;
                    System.out.printf("  skip  %s - %s%n", method.getName(), problem.getMessage());
                } else {
                    failures.add(id);
                    System.out.printf("  FAIL  %s (%d ms)%n", method.getName(), millis);
                    System.out.println(indent(stackTrace(problem)));
                }
            }
        }
        pool.shutdownNow();

        long totalMillis = (System.nanoTime() - started) / 1_000_000;
        System.out.println();
        System.out.printf("Tests: %d passed, %d failed, %d skipped in %.1f s (Java %s, %s %s)%n",
                passed, failures.size(), skipped, totalMillis / 1000.0,
                Runtime.version(), System.getProperty("os.name"), System.getProperty("os.arch"));
        if (!failures.isEmpty()) {
            System.out.println("Failed:");
            for (String failure : failures) {
                System.out.println("  " + failure);
            }
            System.exit(1);
        }
        if (passed == 0) {
            System.err.println("No tests matched.");
            System.exit(2);
        }
        System.exit(0);
    }

    private static Throwable runOne(ExecutorService pool, Class<?> type, Method method) {
        int timeout = method.getAnnotation(Test.class).timeoutSeconds();
        Future<Throwable> future = pool.submit(() -> {
            try {
                Object instance = type.getDeclaredConstructor().newInstance();
                method.invoke(instance);
                return null;
            } catch (InvocationTargetException e) {
                return e.getCause() == null ? e : e.getCause();
            } catch (Throwable e) {
                return e;
            }
        });
        try {
            return future.get(timeout, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            return new AssertionError("timed out after " + timeout + " s");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return e;
        } catch (ExecutionException e) {
            return e.getCause() == null ? e : e.getCause();
        }
    }

    private static boolean matches(String id, List<String> filters) {
        if (filters.isEmpty()) {
            return true;
        }
        String lower = id.toLowerCase(Locale.ROOT);
        for (String filter : filters) {
            if (lower.contains(filter)) {
                return true;
            }
        }
        return false;
    }

    private static List<Method> testMethods(Class<?> type) {
        List<Method> methods = new ArrayList<>();
        if (Modifier.isAbstract(type.getModifiers()) || !Modifier.isPublic(type.getModifiers())) {
            return methods;
        }
        for (Method method : type.getMethods()) {
            if (method.isAnnotationPresent(Test.class)
                    && method.getParameterCount() == 0
                    && !Modifier.isStatic(method.getModifiers())) {
                methods.add(method);
            }
        }
        methods.sort(Comparator.comparing(Method::getName));
        return methods;
    }

    /** Loads every {@code *Test} class found in directory entries of {@code java.class.path}. */
    private static List<Class<?>> discover() throws IOException {
        List<String> names = new ArrayList<>();
        String classPath = System.getProperty("java.class.path", "");
        for (String entry : classPath.split(File.pathSeparator)) {
            if (entry.isBlank()) {
                continue;
            }
            Path root = Path.of(entry);
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(root)) {
                walk.filter(Files::isRegularFile)
                        .map(root::relativize)
                        .map(path -> path.toString().replace(File.separatorChar, '.'))
                        .filter(name -> name.endsWith("Test.class") && !name.contains("$"))
                        .map(name -> name.substring(0, name.length() - ".class".length()))
                        .forEach(names::add);
            }
        }
        names.sort(Comparator.naturalOrder());
        List<Class<?>> classes = new ArrayList<>();
        for (String name : names) {
            try {
                classes.add(Class.forName(name));
            } catch (ClassNotFoundException | LinkageError e) {
                System.err.println("Cannot load test class " + name + ": " + e);
            }
        }
        return classes;
    }

    private static String stackTrace(Throwable error) {
        StringWriter text = new StringWriter();
        error.printStackTrace(new PrintWriter(text));
        return text.toString().stripTrailing();
    }

    private static String indent(String text) {
        return "        " + text.replace("\n", "\n        ");
    }
}
