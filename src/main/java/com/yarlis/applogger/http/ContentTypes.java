/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.http;

import java.util.Locale;

/** Content types for static assets, by file extension. */
final class ContentTypes {

    private ContentTypes() {
    }

    static String forName(String name) {
        int dot = name.lastIndexOf('.');
        String ext = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
        switch (ext) {
            case "html":
            case "htm":
                return "text/html; charset=utf-8";
            case "css":
                return "text/css; charset=utf-8";
            case "js":
            case "mjs":
                return "text/javascript; charset=utf-8";
            case "svg":
                return "image/svg+xml";
            case "png":
                return "image/png";
            case "ico":
                return "image/x-icon";
            case "json":
                return "application/json; charset=utf-8";
            case "txt":
                return "text/plain; charset=utf-8";
            case "woff2":
                return "font/woff2";
            default:
                return "application/octet-stream";
        }
    }
}
