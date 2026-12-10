/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service.windows;

import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Assume;
import com.yarlis.applogger.testkit.Test;
import com.yarlis.applogger.util.Platform;

import java.util.concurrent.atomic.AtomicBoolean;

public class NativeServiceHostTest {

    /** The Java 22+ overlay is only active when the tests run against the multi-release JAR. */
    private static boolean overlayActive() {
        return Platform.javaFeatureVersion() >= 22 && Platform.runsFromJar();
    }

    @Test
    public void notSupportedOffWindows() {
        Assume.that(!Platform.isWindows(), "non-Windows behaviour");
        Assert.isFalse(NativeServiceHost.isSupported(), "native services exist only on Windows");
        Assert.throwsType(UnsupportedOperationException.class,
                () -> NativeServiceHost.run("AppLoggerTest", () -> () -> { }));
    }

    @Test
    public void notSupportedBeforeJava22() {
        Assume.that(Platform.isWindows() && !overlayActive(), "Windows without the Java 22 overlay");
        Assert.isFalse(NativeServiceHost.isSupported(), "baseline class must report unsupported");
    }

    /**
     * Exercises the whole FFM binding (library lookup, downcall handles, upcall stubs,
     * the service table) without needing the Service Control Manager: a process that
     * the SCM did not start is refused with ERROR_FAILED_SERVICE_CONTROLLER_CONNECT,
     * which the host turns into exit code 1 without ever starting the body.
     */
    @Test(timeoutSeconds = 120)
    public void refusesToRunOutsideTheServiceControlManager() {
        Assume.that(Platform.isWindows() && overlayActive(), "Windows with the Java 22 overlay");
        Assert.isTrue(NativeServiceHost.isSupported(), "overlay must report supported on Windows");
        AtomicBoolean started = new AtomicBoolean();
        int exit = NativeServiceHost.run("AppLoggerTest", () -> {
            started.set(true);
            return () -> { };
        });
        Assert.eq(1, exit, "exit code when not started by the SCM");
        Assert.isFalse(started.get(), "the service body must not start outside the SCM");
    }
}
