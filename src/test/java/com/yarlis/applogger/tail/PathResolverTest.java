/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.tail;

import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Assume;
import com.yarlis.applogger.testkit.Temp;
import com.yarlis.applogger.testkit.Test;
import com.yarlis.applogger.util.Platform;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

public class PathResolverTest {

    private final Path dir = Temp.dir();

    private Path file(String name, long ageSeconds) throws IOException {
        Path f = Temp.file(dir, name, "x\n");
        Files.setLastModifiedTime(f, FileTime.fromMillis(1_700_000_000_000L - ageSeconds * 1000));
        return f;
    }

    /** One match whose attributes cannot be read must not hide the readable matches. */
    @Test
    public void unreadableMatchDoesNotDropTheOthers() throws Exception {
        Path newest = file("app-3.log", 0);
        Path locked = file("app-2.log", 10);
        Path oldest = file("app-1.log", 20);
        PathResolver.ModifiedTime failing = f -> {
            if (f.getFileName().toString().equals("app-2.log")) {
                throw new java.nio.file.AccessDeniedException(f.toString());
            }
            return Files.getLastModifiedTime(f);
        };
        Assert.eq(List.of(newest), PathResolver.resolve("app-*.log", dir, false, 10, false, false, failing),
                "newest readable match");
        Assert.eq(List.of(newest, oldest, locked),
                PathResolver.resolve("app-*.log", dir, true, 10, false, false, failing),
                "all matches; the one without a readable time ranks last so its read reports the error");

        PathResolver.ModifiedTime vanishing = f -> {
            if (f.getFileName().toString().equals("app-3.log")) {
                throw new java.nio.file.NoSuchFileException(f.toString());
            }
            return Files.getLastModifiedTime(f);
        };
        Assert.eq(List.of(locked, oldest),
                PathResolver.resolve("app-*.log", dir, true, 10, false, false, vanishing),
                "a match deleted during the walk is simply skipped");
    }

    @Test
    public void literalPaths() throws Exception {
        Path f = file("app.log", 0);
        Assert.eq(List.of(f), PathResolver.resolve("app.log", dir, false, 10));
        Assert.eq(List.of(f), PathResolver.resolve(f.toString(), Path.of("unrelated"), false, 10));
        Assert.eq(List.of(), PathResolver.resolve("missing.log", dir, false, 10));
        Files.createDirectories(dir.resolve("adir"));
        IOException e = Assert.throwsType(IOException.class, () -> PathResolver.resolve("adir", dir, false, 10));
        Assert.contains(e.getMessage(), "not a regular file");
    }

    @Test
    public void newestPicksTheLatestModification() throws Exception {
        file("catalina.2026-12-07.log", 300);
        Path newest = file("catalina.2026-12-09.log", 10);
        file("catalina.2026-12-08.log", 200);
        file("other.log", 0);
        Assert.eq(List.of(newest), PathResolver.resolve("catalina.*.log", dir, false, 10));
        Assert.eq(List.of(newest), PathResolver.resolve(dir + "/catalina.*.log", Path.of("x"), false, 10));
    }

    @Test
    public void tiesPickTheGreatestPath() throws Exception {
        file("b.log", 5);
        Path c = file("c.log", 5);
        file("a.log", 5);
        Assert.eq(List.of(c), PathResolver.resolve("?.log", dir, false, 10));
    }

    @Test
    public void allReturnsTheNewestNNewestFirst() throws Exception {
        Path a = file("a.log", 40);
        Path b = file("b.log", 30);
        Path c = file("c.log", 20);
        Path d = file("d.log", 10);
        Assert.eq(List.of(d, c, b, a), PathResolver.resolve("*.log", dir, true, 10));
        Assert.eq(List.of(d, c), PathResolver.resolve("*.log", dir, true, 2));
        Assert.eq(List.of(), PathResolver.resolve("*.txt", dir, true, 2));
    }

    @Test
    public void backslashPatternsWorkOnEveryOs() throws Exception {
        Path f = Temp.file(dir, "logs/sub/app.log", "x\n");
        Assert.eq(List.of(f), PathResolver.resolve("logs\\sub\\*.log", dir, false, 10));
        Assert.eq(List.of(f), PathResolver.resolve("logs\\**\\app.log", dir, false, 10));
        Assert.eq(List.of(f), PathResolver.resolve("logs/{sub,other}/app.log", dir, false, 10));
    }

    @Test
    public void walkIsBoundedToEightLevels() throws Exception {
        Path shallow = Temp.file(dir, "d1/d2/d3/d4/d5/d6/d7/ok.log", "x\n");          // depth 8
        Temp.file(dir, "d1/d2/d3/d4/d5/d6/d7/d8/too-deep.log", "x\n");                  // depth 9
        List<Path> found = PathResolver.resolve("**/*.log", dir, true, 50);
        Assert.eq(List.of(shallow), found);
    }

    @Test
    public void onlyRegularFilesMatch() throws Exception {
        Files.createDirectories(dir.resolve("dir.log"));
        Path f = file("real.log", 0);
        Assert.eq(List.of(f), PathResolver.resolve("*.log", dir, true, 10));
    }

    @Test
    public void missingBaseDirectoryIsNoMatch() throws Exception {
        Assert.eq(List.of(), PathResolver.resolve("nowhere/*.log", dir, true, 10));
        Assert.eq(List.of(), PathResolver.resolve("C:\\definitely\\not\\here\\*.log", dir, true, 10));
    }

    @Test
    public void unreadableDirectoriesAreTolerated() throws Exception {
        Assume.that(!Platform.isWindows(), "POSIX permissions");
        Path locked = Files.createDirectories(dir.resolve("locked"));
        Temp.file(locked, "hidden.log", "x\n");
        Path visible = Temp.file(dir, "open/visible.log", "x\n");
        try {
            Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("---------"));
        } catch (UnsupportedOperationException e) {
            Assume.skip("no POSIX permissions");
        }
        try {
            List<Path> found = PathResolver.resolve("**/*.log", dir, true, 50);
            Assert.isTrue(found.contains(visible), "visible file found: " + found);
        } finally {
            Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("rwx------"));
        }
    }

    @Test
    public void caseInsensitiveWhenAsked() throws Exception {
        Path f = file("App.LOG", 0);
        Assert.eq(List.of(f), PathResolver.resolve("app.*", dir, false, 10, true));
        if (!Platform.isWindows()) {
            Assert.eq(List.of(), PathResolver.resolve("app.*", dir, false, 10, false));
        }
    }
}
