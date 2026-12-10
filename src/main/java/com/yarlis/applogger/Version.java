/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/**
 * Build metadata. The build writes {@code version.properties} next to this class;
 * when it is missing (classes compiled by hand) the version is {@code 0.0.0-dev}.
 */
public final class Version {

    /** Product name as it appears in output and HTTP responses. */
    public static final String NAME = "App Logger";

    private static final String DEV = "0.0.0-dev";
    private static final Properties PROPS = load();

    private Version() {
    }

    /** Semantic version, e.g. {@code 0.1.0}. */
    public static String get() {
        return value("version", DEV);
    }

    /** Build timestamp (ISO-8601) or {@code unknown}. */
    public static String built() {
        return value("built", "unknown");
    }

    /** Short commit id or {@code unknown}. */
    public static String commit() {
        return value("commit", "unknown");
    }

    /** {@code App Logger 0.1.0}. */
    public static String banner() {
        return NAME + " " + get();
    }

    private static String value(String key, String fallback) {
        String value = PROPS.getProperty(key);
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static Properties load() {
        Properties props = new Properties();
        try (InputStream in = Version.class.getResourceAsStream("version.properties")) {
            if (in != null) {
                props.load(in);
            }
        } catch (IOException | RuntimeException ignored) {
            // fall through to the manifest
        }
        if (props.getProperty("version") == null) {
            Package pkg = Version.class.getPackage();
            String manifest = pkg == null ? null : pkg.getImplementationVersion();
            if (manifest != null && !manifest.isBlank()) {
                props.setProperty("version", manifest);
            }
        }
        return props;
    }
}
