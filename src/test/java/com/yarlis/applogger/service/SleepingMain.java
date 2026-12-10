/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

/** Helper process for {@link ProcessCommandRunnerTest}: prints its arguments, then sleeps or exits. */
public final class SleepingMain {

    private SleepingMain() {
    }

    public static void main(String[] args) throws Exception {
        System.out.println("out:" + String.join(",", args));
        System.err.println("err-line");
        System.out.flush();
        if (args.length > 0 && args[0].equals("sleep")) {
            Thread.sleep(60_000);
        }
        if (args.length > 0 && args[0].equals("exit7")) {
            System.exit(7);
        }
    }
}
