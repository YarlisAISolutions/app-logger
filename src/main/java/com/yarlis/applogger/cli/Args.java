/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.cli;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Parsed options of one command. Options accept {@code --name value} and
 * {@code --name=value}; {@code --} ends option parsing.
 */
final class Args {

    private final Map<String, List<String>> values = new LinkedHashMap<>();
    private final Set<String> flags = new HashSet<>();
    private final List<String> positionals = new ArrayList<>();

    private Args() {
    }

    /**
     * @param args         the arguments after the command word
     * @param valueOptions options that take a value (without the leading dashes)
     * @param flagOptions  options without a value
     * @param repeatable   value options that may be given more than once
     */
    static Args parse(List<String> args, Set<String> valueOptions, Set<String> flagOptions, Set<String> repeatable)
            throws UsageException {
        Args parsed = new Args();
        boolean optionsDone = false;
        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            if (optionsDone || !arg.startsWith("--") || arg.equals("-")) {
                if (!optionsDone && arg.startsWith("-") && arg.length() > 1 && !arg.equals("-")) {
                    throw new UsageException("unknown option '" + arg + "'");
                }
                parsed.positionals.add(arg);
                continue;
            }
            if (arg.equals("--")) {
                optionsDone = true;
                continue;
            }
            String name = arg.substring(2);
            String value = null;
            int eq = name.indexOf('=');
            if (eq >= 0) {
                value = name.substring(eq + 1);
                name = name.substring(0, eq);
            }
            if (flagOptions.contains(name)) {
                if (value != null) {
                    throw new UsageException("option --" + name + " does not take a value");
                }
                parsed.flags.add(name);
            } else if (valueOptions.contains(name)) {
                if (value == null) {
                    if (i + 1 >= args.size()) {
                        throw new UsageException("option --" + name + " needs a value");
                    }
                    value = args.get(++i);
                }
                List<String> list = parsed.values.computeIfAbsent(name, k -> new ArrayList<>());
                if (!list.isEmpty() && !repeatable.contains(name)) {
                    throw new UsageException("option --" + name + " given more than once");
                }
                list.add(value);
            } else {
                throw new UsageException("unknown option '--" + name + "'");
            }
        }
        return parsed;
    }

    /** The value of {@code name}, or {@code null}. */
    String value(String name) {
        List<String> list = values.get(name);
        return list == null || list.isEmpty() ? null : list.get(0);
    }

    List<String> values(String name) {
        List<String> list = values.get(name);
        return list == null ? List.of() : List.copyOf(list);
    }

    boolean has(String name) {
        return values.containsKey(name) || flags.contains(name);
    }

    boolean flag(String name) {
        return flags.contains(name);
    }

    List<String> positionals() {
        return List.copyOf(positionals);
    }
}
