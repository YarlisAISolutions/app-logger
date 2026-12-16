/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.repo;

import com.yarlis.applogger.Version;
import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Assume;
import com.yarlis.applogger.testkit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Files in the repository that must stay in step with each other. These tests read the
 * source tree, so they are skipped when the tests do not run from a checkout.
 */
public class RepositoryFilesTest {

    private static Path root() {
        Path dir = Path.of("").toAbsolutePath();
        for (int i = 0; i < 6 && dir != null; i++) {
            if (Files.isRegularFile(dir.resolve("VERSION")) && Files.isRegularFile(dir.resolve("build/Build.java"))) {
                return dir;
            }
            dir = dir.getParent();
        }
        Assume.skip("not running from a checkout of the repository");
        return null;
    }

    private static String read(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    /** Other coding agents read AGENTS.md; it must say what CLAUDE.md says. */
    @Test
    public void agentsMdMirrorsClaudeMd() throws Exception {
        Path root = root();
        String claude = read(root.resolve("CLAUDE.md"));
        String agents = read(root.resolve("AGENTS.md"));
        Assert.isTrue(claude.startsWith("# CLAUDE.md"), "CLAUDE.md title");
        Assert.isTrue(agents.startsWith("# AGENTS.md"), "AGENTS.md title");
        Assert.eq(claude.substring(claude.indexOf('\n')), agents.substring(agents.indexOf('\n')),
                "AGENTS.md and CLAUDE.md are identical below the title line");
    }

    /** The Claude Code plugin manifest names this version, the skill and a real icon. */
    @Test
    public void claudePluginManifestsMatchTheProject() throws Exception {
        Path root = root();
        String plugin = read(root.resolve(".claude-plugin/plugin.json"));
        String marketplace = read(root.resolve(".claude-plugin/marketplace.json"));
        String version = read(root.resolve("VERSION")).trim();
        Assert.eq(version, Version.get(), "the build stamps the VERSION file");

        Assert.eq("app-logger", field(plugin, "name"), "plugin name");
        Assert.eq(version, field(plugin, "version"), "plugin.json version equals the VERSION file");
        Assert.isTrue(Files.isRegularFile(root.resolve(field(plugin, "icon"))), "the plugin icon exists");
        Assert.eq("app-logger", field(marketplace, "name"), "marketplace name");
        Assert.contains(marketplace, "\"source\": \"./\"");
        // the plugin's skills directory is the repository's skills directory
        Assert.isTrue(Files.isRegularFile(root.resolve("skills/app-logger/SKILL.md")), "skills/app-logger/SKILL.md");
    }

    /** The npx launcher installs the release with its own version, and stays dependency-free. */
    @Test
    public void npmPackageMatchesTheProject() throws Exception {
        Path root = root();
        String pkg = read(root.resolve("npm/package.json"));
        String version = read(root.resolve("VERSION")).trim();
        Assert.eq("@app-logger/app-logger", field(pkg, "name"), "npm package name");
        Assert.eq(version, field(pkg, "version"), "npm/package.json version equals the VERSION file");
        Assert.eq("bin/applogger.js", field(pkg, "applogger"), "the applogger command");
        Assert.isTrue(Files.isRegularFile(root.resolve("npm/bin/applogger.js")), "npm/bin/applogger.js");
        Assert.isTrue(!pkg.contains("ependencies\""), "the npm package has no dependencies of any kind");
    }

    /** The one-liners in the README and in the skill point at installers that exist. */
    @Test
    public void installersAreWhereTheDocsSayTheyAre() throws Exception {
        Path root = root();
        String sh = read(root.resolve("install.sh"));
        String ps1 = read(root.resolve("install.ps1"));
        Assert.isTrue(sh.startsWith("#!/bin/sh\n"), "install.sh is a POSIX sh script");
        Assert.isTrue(sh.trim().endsWith("main \"$@\""), "install.sh runs nothing until it has arrived completely");
        Assert.isTrue(ps1.trim().endsWith("} @args"), "install.ps1 runs inside one script block");
        for (String text : new String[] {sh, ps1}) {
            Assert.isTrue(text.chars().allMatch(c -> c < 128), "installers are plain ASCII");
            Assert.contains(text, "YarlisAISolutions/app-logger");
            Assert.contains(text, "SHA256SUMS");
        }
        String shUrl = "https://raw.githubusercontent.com/YarlisAISolutions/app-logger/main/install.sh";
        String psUrl = "https://raw.githubusercontent.com/YarlisAISolutions/app-logger/main/install.ps1";
        for (String doc : new String[] {"README.md", "skills/app-logger/SKILL.md"}) {
            String text = read(root.resolve(doc));
            Assert.contains(text, "curl -fsSL " + shUrl + " | sh");
            Assert.contains(text, "irm " + psUrl + " | iex");
        }
    }

    private static String field(String json, String name) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(name) + "\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
        Assert.isTrue(m.find(), "field \"" + name + "\" in " + json);
        return m.group(1);
    }
}
