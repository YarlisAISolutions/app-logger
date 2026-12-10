/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.http;

/** Thrown by route code to answer with a JSON error. */
final class HttpError extends Exception {

    private static final long serialVersionUID = 1L;

    final int status;
    final String code;

    HttpError(int status, String code, String message) {
        super(message, null, false, false);
        this.status = status;
        this.code = code;
    }

    static HttpError badRequest(String message) {
        return new HttpError(400, "bad_request", message);
    }

    static HttpError notFound(String message) {
        return new HttpError(404, "not_found", message);
    }

    Response toResponse() {
        Response response = Response.error(status, code, getMessage());
        if (status == 401) {
            response.header("WWW-Authenticate", "Bearer realm=\"App Logger\"");
        }
        return response;
    }
}
