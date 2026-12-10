/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.cli;

import com.yarlis.applogger.App;
import com.yarlis.applogger.config.AdHocConfig;
import com.yarlis.applogger.config.Config;
import com.yarlis.applogger.util.Log;

import java.io.PrintStream;
import java.net.BindException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/** {@code applogger run}: start and block until shutdown. */
final class RunCommand {

    static final Set<String> VALUE_OPTIONS =
            Set.of("config", "log-file", "file", "lines", "interval", "port", "host", "token");
    private static final Set<String> AD_HOC_ONLY = Set.of("lines", "interval", "port", "host", "token");

    /** Environment variable for the ad hoc token, used when {@code --token} is absent. */
    static final String TOKEN_ENV = "APPLOGGER_TOKEN";
    /** Environment lookup; replaced in tests. */
    static volatile Function<String, String> env = System::getenv;

    private static volatile boolean shuttingDown;
    /** Test hook: called with the running application once it listens. */
    static volatile Consumer<App> onStarted;

    private RunCommand() {
    }

    static boolean shuttingDown() {
        return shuttingDown;
    }

    static int run(List<String> rawArgs, PrintStream out, PrintStream err) throws Exception {
        Args args = Args.parse(rawArgs, VALUE_OPTIONS, Set.of(), Set.of("file"));
        if (!args.positionals().isEmpty()) {
            throw new UsageException("unexpected argument '" + args.positionals().get(0) + "'");
        }
        Config config;
        if (args.has("file")) {
            if (args.has("config")) {
                throw new UsageException("use either --config or --file, not both");
            }
            String token = args.value("token");
            if (token == null) {
                String fromEnv = env.apply(TOKEN_ENV);
                token = fromEnv == null || fromEnv.isBlank() ? null : fromEnv.trim();
            }
            config = AdHocConfig.build(args.values("file"), args.value("lines"), args.value("interval"),
                    args.value("host"), args.value("port"), token, Path.of("").toAbsolutePath());
            if (config.server().token() == null
                    && !java.net.InetAddress.getByName(config.server().host()).isLoopbackAddress()) {
                throw new UsageException("--host " + config.server().host() + " exposes the logs beyond this"
                        + " machine and needs a token (--token, or the " + TOKEN_ENV + " environment variable;"
                        + " anonymous access to other machines is only possible through a configuration file"
                        + " with allow-anonymous = true)");
            }
        } else {
            for (String option : AD_HOC_ONLY) {
                if (args.has(option)) {
                    throw new UsageException("--" + option + " only applies together with --file;"
                            + " set it in the configuration file instead");
                }
            }
            config = Main.loadConfig(args.value("config"));
        }
        if (args.value("log-file") != null) {
            Log.pinFile(Path.of(args.value("log-file")).toAbsolutePath());
        }
        return serve(config, err);
    }

    /** Starts {@code config}, blocks until the app is closed (normally by the shutdown hook). */
    static int serve(Config config, PrintStream err) throws Exception {
        App app;
        try {
            app = App.start(config);
        } catch (BindException e) {
            String where = config.server().host() + ":" + config.server().port();
            String reason = e.getMessage() == null ? "" : e.getMessage();
            if (reason.toLowerCase(java.util.Locale.ROOT).contains("in use")) {
                err.println("applogger: cannot listen on " + where
                        + ": the port is already in use (choose another port or stop the other program)");
            } else {
                // e.g. "Cannot assign requested address": the host is not an address of this machine
                err.println("applogger: cannot listen on " + where + ": " + reason
                        + " (check that [server] host is an address of this machine and the port is allowed)");
            }
            return Main.FAILURE;
        } catch (IllegalStateException e) {
            err.println("applogger: " + e.getMessage());
            return Main.USAGE;
        }
        Thread hook = new Thread(() -> {
            shuttingDown = true;
            app.close();
        }, "applogger-shutdown");
        Runtime.getRuntime().addShutdownHook(hook);
        Consumer<App> listener = onStarted;
        if (listener != null) {
            listener.accept(app);
        }
        try {
            app.awaitTermination();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            app.close();
        }
        if (!shuttingDown) {
            try {
                Runtime.getRuntime().removeShutdownHook(hook);
            } catch (IllegalStateException ignored) {
                // shutdown already in progress
            }
        }
        return Main.OK;
    }
}
