/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.service;

/** Generic "run it in the background yourself" recipe for systems without a supported service manager. */
public final class NohupRecipe {

    private NohupRecipe() {
    }

    public static String render(ServiceSpec spec) {
        return "# App Logger cannot register itself with this system's service manager.\n"
                + "# Start it in the background (add the line to your init system or an\n"
                + "# '@reboot' crontab entry to start it at boot):\n"
                + "nohup " + Text.sh(spec.commandLine(Text::unixPath, true)) + " >/dev/null 2>&1 &\n";
    }
}
