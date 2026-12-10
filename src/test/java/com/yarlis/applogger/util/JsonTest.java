/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.util;

import com.yarlis.applogger.http.MiniJson;
import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class JsonTest {

    @Test
    public void writesScalars() {
        Assert.eq("null", Json.stringify(null));
        Assert.eq("true", Json.stringify(true));
        Assert.eq("false", Json.stringify(Boolean.FALSE));
        Assert.eq("42", Json.stringify(42));
        Assert.eq("-7", Json.stringify(-7L));
        Assert.eq("1.5", Json.stringify(1.5));
        Assert.eq("3", Json.stringify(3.0));
        Assert.eq("null", Json.stringify(Double.NaN));
        Assert.eq("null", Json.stringify(Double.POSITIVE_INFINITY));
        Assert.eq("\"hi\"", Json.stringify("hi"));
        Assert.eq("\"2026-12-09T23:40:00Z\"", Json.stringify(Instant.parse("2026-12-09T23:40:00Z")));
    }

    @Test
    public void escapesQuotesBackslashesAndControls() {
        Assert.eq("\"a\\\"b\"", Json.quote("a\"b"));
        Assert.eq("\"C:\\\\logs\\\\app.log\"", Json.quote("C:\\logs\\app.log"));
        Assert.eq("\"\\u000a\\u000d\\u0009\\u0000\\u001f\"", Json.quote("\n\r\t\u0000\u001f"));
        Assert.eq("\"\\u007f\\u2028\\u2029\"", Json.quote("\u007f\u2028\u2029"));
        Assert.eq("\" ~/<>&'\"", Json.quote(" ~/<>&'"));
        Assert.eq("null", Json.quote(null));
    }

    @Test
    public void keepsValidSurrogatePairsAndReplacesLoneOnes() {
        String smile = "\uD83D\uDE00";
        Assert.eq("\"" + smile + "\"", Json.quote(smile));
        Assert.eq("\"a\uFFFDb\"", Json.quote("a\uD83Db"));        // lone high
        Assert.eq("\"a\uFFFDb\"", Json.quote("a\uDE00b"));        // lone low
        Assert.eq("\"\uFFFD\"", Json.quote("\uD83D"));            // high at the end
        Assert.eq("\"\uFFFD\uFFFD\"", Json.quote("\uDE00\uD83D"));  // reversed pair
        // The output must survive UTF-8 encoding unchanged.
        String out = Json.quote("x\uD800y");
        Assert.eq(out, new String(out.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8));
    }

    @Test
    public void writesNestedStructuresInOrder() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("b", 1);
        map.put("a", List.of("x", 2, true));
        map.put("n", null);
        map.put("o", Map.of());
        map.put("arr", new Object[] {1, "two"});
        map.put("path", Path.of("logs"));
        Assert.eq("{\"b\":1,\"a\":[\"x\",2,true],\"n\":null,\"o\":{},\"arr\":[1,\"two\"],\"path\":\"logs\"}",
                Json.stringify(map));
        Assert.eq("[]", Json.stringify(List.of()));
    }

    @Test
    public void errorBody() {
        Assert.eq("{\"error\":\"not_found\",\"message\":\"No \\\"x\\\"\"}", Json.error("not_found", "No \"x\""));
    }

    @Test
    public void roundTripsThroughAParser() {
        StringBuilder all = new StringBuilder();
        for (char c = 0; c < 0x80; c++) {
            all.append(c);
        }
        all.append("é€\uD83D\uDE00");
        Object parsed = MiniJson.parse(Json.stringify(Arrays.asList(all.toString(), "end")));
        Assert.eq(List.of(all.toString(), "end"), parsed);
    }
}
