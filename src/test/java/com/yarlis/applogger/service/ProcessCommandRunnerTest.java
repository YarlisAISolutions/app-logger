/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Test;
import com.yarlis.applogger.util.Platform;

import java.time.Duration;
import java.util.List;

/** The real ProcessBuilder runner, exercised with a small Java helper process. */
public class ProcessCommandRunnerTest {

    private static List<String> helper(String... args) {
        List<String> command = new java.util.ArrayList<>(List.of(Platform.javaExecutable().toString(),
                "-cp", System.getProperty("java.class.path"), SleepingMain.class.getName()));
        command.addAll(List.of(args));
        return command;
    }

    @Test
    public void capturesMergedOutputAndExitCode() {
        CommandRunner.Result result = new ProcessCommandRunner().run(helper("a b", "\u00FC"), Duration.ofSeconds(30));
        Assert.eq(0, result.exitCode(), result.output());
        Assert.isTrue(result.ok(), "ok");
        Assert.contains(result.output(), "out:a b,");
        Assert.contains(result.output(), "err-line");
        CommandRunner.Result seven = new ProcessCommandRunner().run(helper("exit7"), Duration.ofSeconds(30));
        Assert.eq(7, seven.exitCode());
        Assert.isFalse(seven.ok(), "not ok");
    }

    @Test
    public void timesOut() {
        long t0 = System.nanoTime();
        CommandRunner.Result result = new ProcessCommandRunner().run(helper("sleep"), Duration.ofSeconds(2));
        Assert.isTrue(result.timedOut(), "timed out");
        Assert.isFalse(result.ok(), "not ok");
        Assert.isTrue((System.nanoTime() - t0) / 1_000_000_000L < 20, "killed promptly");
        Assert.contains(result.output(), "out:sleep");
    }

    @Test
    public void missingProgramIsAResultNotAnException() {
        CommandRunner.Result result = new ProcessCommandRunner().run(
                List.of("applogger-no-such-program-xyz"), Duration.ofSeconds(5));
        Assert.eq(127, result.exitCode());
        Assert.contains(result.output(), "cannot run 'applogger-no-such-program-xyz'");
        Assert.eq(127, new ProcessCommandRunner().run(List.of(), Duration.ofSeconds(5)).exitCode());
    }
}
