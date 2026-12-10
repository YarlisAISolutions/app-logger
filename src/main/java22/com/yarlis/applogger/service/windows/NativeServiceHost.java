/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service.windows;

import com.yarlis.applogger.util.Log;
import com.yarlis.applogger.util.Platform;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.StructLayout;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;

/**
 * Hosts App Logger as a real Windows service using only the JDK.
 *
 * <p>This is the Java 22+ version of the class (multi-release JAR overlay). It
 * uses the Foreign Function &amp; Memory API to call the Win32 service functions in
 * {@code Advapi32.dll} directly, so no native wrapper (WinSW, NSSM, procrun) and no
 * JNI code is needed.
 *
 * <p>How a Windows service works, and what this class does:
 * <ol>
 *   <li>The Service Control Manager (SCM) starts our {@code java.exe} process.</li>
 *   <li>The main thread must promptly call {@code StartServiceCtrlDispatcherW}
 *       with a table naming the service and its {@code ServiceMain} callback.
 *       That call blocks until the service has stopped.</li>
 *   <li>The SCM calls {@code ServiceMain} on a new thread. We register a control
 *       handler, report {@code START_PENDING}, start the application, report
 *       {@code RUNNING}, then wait.</li>
 *   <li>On "stop" or system shutdown the SCM invokes the control handler, which
 *       releases the waiting thread; we close the application and report
 *       {@code STOPPED}.</li>
 * </ol>
 *
 * <p>Both callbacks are FFM upcall stubs. {@code ServiceMain} arrives on a thread
 * the JVM has never seen; the JVM attaches it automatically for the upcall.
 */
public final class NativeServiceHost {

    // --- winsvc.h / winerror.h constants
    private static final int SERVICE_WIN32_OWN_PROCESS = 0x0000_0010;

    private static final int SERVICE_STOPPED = 1;
    private static final int SERVICE_START_PENDING = 2;
    private static final int SERVICE_STOP_PENDING = 3;
    private static final int SERVICE_RUNNING = 4;

    private static final int SERVICE_ACCEPT_STOP = 0x0000_0001;
    private static final int SERVICE_ACCEPT_SHUTDOWN = 0x0000_0004;

    private static final int SERVICE_CONTROL_STOP = 1;
    private static final int SERVICE_CONTROL_INTERROGATE = 4;
    private static final int SERVICE_CONTROL_SHUTDOWN = 5;

    private static final int NO_ERROR = 0;
    private static final int ERROR_CALL_NOT_IMPLEMENTED = 120;
    private static final int ERROR_FAILED_SERVICE_CONTROLLER_CONNECT = 1063;
    private static final int ERROR_SERVICE_SPECIFIC_ERROR = 1066;

    /** {@code SERVICE_STATUS}: seven DWORDs. */
    private static final long STATUS_SIZE = 7L * Integer.BYTES;
    private static final long OFF_SERVICE_TYPE = 0;
    private static final long OFF_CURRENT_STATE = 4;
    private static final long OFF_CONTROLS_ACCEPTED = 8;
    private static final long OFF_WIN32_EXIT_CODE = 12;
    private static final long OFF_SPECIFIC_EXIT_CODE = 16;
    private static final long OFF_CHECK_POINT = 20;
    private static final long OFF_WAIT_HINT = 24;

    private static final int START_WAIT_HINT_MILLIS = 30_000;
    private static final int STOP_WAIT_HINT_MILLIS = 15_000;

    // --- one service per process, so plain statics are enough
    private static final CountDownLatch STOP_REQUESTED = new CountDownLatch(1);
    private static final Object STATUS_LOCK = new Object();

    private static volatile ServiceBody body;
    private static volatile MemorySegment serviceName = MemorySegment.NULL;
    private static volatile MemorySegment statusHandle = MemorySegment.NULL;
    private static volatile MemorySegment handlerStub = MemorySegment.NULL;
    private static volatile MethodHandle registerServiceCtrlHandlerEx;
    private static volatile MethodHandle setServiceStatus;
    private static volatile int exitCode;
    private static int checkPoint;
    private static boolean stoppedReported;     // guarded by STATUS_LOCK

    private NativeServiceHost() {
    }

    /** {@code true} on Windows (this class only loads on Java 22 or newer). */
    public static boolean isSupported() {
        return Platform.isWindows();
    }

    /**
     * Connects this process to the Service Control Manager, runs {@code serviceBody}
     * and blocks until the service has stopped.
     *
     * @return the process exit code: 0 after a clean stop, 1 on failure
     */
    @SuppressWarnings("restricted")   // FFM linker calls are "restricted"; the JAR manifest enables native access
    public static int run(String name, ServiceBody serviceBody) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(serviceBody, "serviceBody");
        if (!isSupported()) {
            throw new UnsupportedOperationException("Native Windows services are only available on Windows");
        }
        try {
            Linker linker = Linker.nativeLinker();
            Arena arena = Arena.global();   // stubs and strings must live as long as the process
            SymbolLookup advapi = SymbolLookup.libraryLookup("Advapi32", arena);

            MethodHandle startServiceCtrlDispatcher = linker.downcallHandle(
                    advapi.find("StartServiceCtrlDispatcherW").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS),
                    Linker.Option.captureCallState("GetLastError"));
            registerServiceCtrlHandlerEx = linker.downcallHandle(
                    advapi.find("RegisterServiceCtrlHandlerExW").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            setServiceStatus = linker.downcallHandle(
                    advapi.find("SetServiceStatus").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));

            MethodHandles.Lookup lookup = MethodHandles.lookup();
            // VOID WINAPI ServiceMain(DWORD dwArgc, LPWSTR *lpszArgv)
            MemorySegment serviceMainStub = linker.upcallStub(
                    lookup.findStatic(NativeServiceHost.class, "serviceMain",
                            MethodType.methodType(void.class, int.class, MemorySegment.class)),
                    FunctionDescriptor.ofVoid(ValueLayout.JAVA_INT, ValueLayout.ADDRESS),
                    arena);
            // DWORD WINAPI HandlerEx(DWORD dwControl, DWORD dwEventType, LPVOID lpEventData, LPVOID lpContext)
            handlerStub = linker.upcallStub(
                    lookup.findStatic(NativeServiceHost.class, "handlerEx",
                            MethodType.methodType(int.class, int.class, int.class,
                                    MemorySegment.class, MemorySegment.class)),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS),
                    arena);

            serviceName = wideString(arena, name);
            body = serviceBody;

            // SERVICE_TABLE_ENTRYW table[2] = { { name, ServiceMain }, { NULL, NULL } }
            long pointer = ValueLayout.ADDRESS.byteSize();
            MemorySegment table = arena.allocate(pointer * 4, ValueLayout.ADDRESS.byteAlignment());
            table.set(ValueLayout.ADDRESS, 0, serviceName);
            table.set(ValueLayout.ADDRESS, pointer, serviceMainStub);
            table.set(ValueLayout.ADDRESS, pointer * 2, MemorySegment.NULL);
            table.set(ValueLayout.ADDRESS, pointer * 3, MemorySegment.NULL);

            StructLayout captureLayout = Linker.Option.captureStateLayout();
            MemorySegment captured = arena.allocate(captureLayout.byteSize(), captureLayout.byteAlignment());

            // Blocks until the service reports SERVICE_STOPPED.
            int ok = (int) startServiceCtrlDispatcher.invokeExact(captured, table);
            if (ok == 0) {
                int error = captured.get(ValueLayout.JAVA_INT,
                        captureLayout.byteOffset(MemoryLayout.PathElement.groupElement("GetLastError")));
                if (error == ERROR_FAILED_SERVICE_CONTROLLER_CONNECT) {
                    Log.error("'service run-native' can only be started by the Windows Service Control Manager. "
                            + "Use 'applogger service install' and 'applogger service start' instead "
                            + "(Windows error " + error + ").");
                } else {
                    Log.error("Could not connect to the Windows Service Control Manager (Windows error "
                            + error + ").");
                }
                return 1;
            }
            return exitCode;
        } catch (Throwable failure) {
            Log.error("Native Windows service host failed", failure);
            return 1;
        }
    }

    // ------------------------------------------------------------------ callbacks (invoked from native code)

    /** {@code ServiceMain}: runs on a thread created by the SCM for the lifetime of the service. */
    @SuppressWarnings("unused")
    private static void serviceMain(int argc, MemorySegment argv) {
        try {
            MemorySegment handle = (MemorySegment) registerServiceCtrlHandlerEx.invokeExact(
                    serviceName, handlerStub, MemorySegment.NULL);
            if (handle.address() == 0L) {
                // Without a status handle nothing can be reported and the dispatcher would wait
                // until the SCM gives up on the start. End the process now instead.
                Log.error("RegisterServiceCtrlHandlerEx failed; the service cannot report its status.");
                Log.close();
                Runtime.getRuntime().halt(1);
                return;
            }
            statusHandle = handle;
            report(SERVICE_START_PENDING, NO_ERROR, 0, START_WAIT_HINT_MILLIS);

            AutoCloseable application;
            try {
                application = body.start();
            } catch (Throwable startFailure) {
                Log.error("App Logger failed to start as a Windows service", startFailure);
                exitCode = 1;
                report(SERVICE_STOPPED, ERROR_SERVICE_SPECIFIC_ERROR, 1, 0);
                return;
            }

            report(SERVICE_RUNNING, NO_ERROR, 0, 0);
            Log.info("Running as a Windows service.");

            STOP_REQUESTED.await();

            report(SERVICE_STOP_PENDING, NO_ERROR, 0, STOP_WAIT_HINT_MILLIS);
            try {
                if (application != null) {
                    application.close();
                }
            } catch (Throwable stopFailure) {
                Log.warn("Error while stopping", stopFailure);
            }
            Log.info("Windows service stopped.");
            report(SERVICE_STOPPED, NO_ERROR, 0, 0);
        } catch (Throwable unexpected) {
            // An exception must never escape into native code: that would abort the JVM.
            exitCode = 1;
            try {
                Log.error("Windows service terminated unexpectedly", unexpected);
                report(SERVICE_STOPPED, ERROR_SERVICE_SPECIFIC_ERROR, 2, 0);
            } catch (Throwable ignored) {
                // nothing left to do
            }
        }
    }

    /** {@code HandlerEx}: called by the SCM on the dispatcher thread for every control request. */
    @SuppressWarnings("unused")
    private static int handlerEx(int control, int eventType, MemorySegment eventData, MemorySegment context) {
        try {
            switch (control) {
                case SERVICE_CONTROL_STOP:
                case SERVICE_CONTROL_SHUTDOWN:
                    report(SERVICE_STOP_PENDING, NO_ERROR, 0, STOP_WAIT_HINT_MILLIS);
                    STOP_REQUESTED.countDown();
                    return NO_ERROR;
                case SERVICE_CONTROL_INTERROGATE:
                    return NO_ERROR;
                default:
                    return ERROR_CALL_NOT_IMPLEMENTED;
            }
        } catch (Throwable unexpected) {
            STOP_REQUESTED.countDown();
            return NO_ERROR;
        }
    }

    // ------------------------------------------------------------------ helpers

    /** Fills a {@code SERVICE_STATUS} and hands it to the SCM. */
    private static void report(int state, int win32ExitCode, int specificExitCode, int waitHintMillis)
            throws Throwable {
        synchronized (STATUS_LOCK) {
            MemorySegment handle = statusHandle;
            if (handle.address() == 0L || stoppedReported) {
                // After SERVICE_STOPPED the SCM may already be tearing the process down;
                // Microsoft warns against any further SetServiceStatus call (a late STOP or
                // SHUTDOWN control can still reach the handler).
                return;
            }
            stoppedReported = state == SERVICE_STOPPED;
            boolean pending = state == SERVICE_START_PENDING || state == SERVICE_STOP_PENDING;
            try (Arena scratch = Arena.ofConfined()) {
                MemorySegment status = scratch.allocate(STATUS_SIZE, Integer.BYTES);
                status.set(ValueLayout.JAVA_INT, OFF_SERVICE_TYPE, SERVICE_WIN32_OWN_PROCESS);
                status.set(ValueLayout.JAVA_INT, OFF_CURRENT_STATE, state);
                status.set(ValueLayout.JAVA_INT, OFF_CONTROLS_ACCEPTED,
                        state == SERVICE_RUNNING ? SERVICE_ACCEPT_STOP | SERVICE_ACCEPT_SHUTDOWN : 0);
                status.set(ValueLayout.JAVA_INT, OFF_WIN32_EXIT_CODE, win32ExitCode);
                status.set(ValueLayout.JAVA_INT, OFF_SPECIFIC_EXIT_CODE, specificExitCode);
                status.set(ValueLayout.JAVA_INT, OFF_CHECK_POINT, pending ? ++checkPoint : 0);
                status.set(ValueLayout.JAVA_INT, OFF_WAIT_HINT, waitHintMillis);
                int ok = (int) setServiceStatus.invokeExact(handle, status);
                if (ok == 0) {
                    Log.warn("SetServiceStatus was rejected for state " + state + ".");
                }
            }
        }
    }

    /** Allocates a NUL-terminated UTF-16 string (Windows {@code LPCWSTR}). */
    private static MemorySegment wideString(Arena arena, String text) {
        MemorySegment segment = arena.allocate((text.length() + 1L) * Character.BYTES, Character.BYTES);
        for (int i = 0; i < text.length(); i++) {
            segment.set(ValueLayout.JAVA_CHAR, (long) i * Character.BYTES, text.charAt(i));
        }
        segment.set(ValueLayout.JAVA_CHAR, (long) text.length() * Character.BYTES, (char) 0);
        return segment;
    }
}
