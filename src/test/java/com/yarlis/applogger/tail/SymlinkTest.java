/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.tail;

import com.yarlis.applogger.config.Defaults;
import com.yarlis.applogger.config.Match;
import com.yarlis.applogger.config.SourceConfig;
import com.yarlis.applogger.scan.Scanner;
import com.yarlis.applogger.scan.SourceSnapshot;
import com.yarlis.applogger.scan.Status;
import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Assume;
import com.yarlis.applogger.testkit.Temp;
import com.yarlis.applogger.testkit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/** {@code follow-symlinks}: a writable log directory must not let anyone redirect what App Logger reads. */
public class SymlinkTest {

    private final Path dir = Temp.dir();

    private static void link(Path link, Path target) {
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            Assume.skip("symbolic links not available here: " + e);
        }
    }

    private SourceConfig source(String path, boolean follow) {
        Defaults d = new Defaults(10, Duration.ofMinutes(1), StandardCharsets.UTF_8, 8192, 1 << 20, Match.ALL, 10,
                follow);
        return SourceConfig.of("s", path, dir, d);
    }

    @Test
    public void literalSymlinkIsRefusedUnlessFollowed() throws Exception {
        Path secret = Temp.file(dir, "secret.txt", "root:secret-hash\n");
        Path log = dir.resolve("app.log");
        link(log, secret);

        IOException e = Assert.throwsType(IOException.class,
                () -> PathResolver.resolve("app.log", dir, false, 10, false, false));
        Assert.eq(log + " is a symbolic link; set follow-symlinks = true for this source if you trust it",
                e.getMessage());
        Assert.eq(List.of(log), PathResolver.resolve("app.log", dir, false, 10, false, true));

        SourceSnapshot refused = Scanner.scan(source("app.log", false), null);
        Assert.eq(Status.ERROR, refused.status());
        Assert.contains(refused.error(), "is a symbolic link; set follow-symlinks = true");
        Assert.eq(0, refused.lineCount());

        SourceSnapshot followed = Scanner.scan(source("app.log", true), null);
        Assert.eq(Status.OK, followed.status());
        Assert.eq(List.of("root:secret-hash"), followed.files().get(0).lines());
    }

    @Test
    public void danglingSymlinkIsRefusedToo() throws Exception {
        link(dir.resolve("app.log"), dir.resolve("does-not-exist"));
        Assert.throwsType(IOException.class, () -> PathResolver.resolve("app.log", dir, false, 10, false, false));
        Assert.eq(List.of(), PathResolver.resolve("app.log", dir, false, 10, false, true));
    }

    @Test
    public void tailReaderRefusesASymlinkSwappedInAfterResolution() throws Exception {
        Path secret = Temp.file(dir, "secret.txt", "secret\n");
        Path log = dir.resolve("app.log");
        link(log, secret);
        TailOptions o = TailOptions.of(5);
        IOException e = Assert.throwsType(IOException.class, () -> TailReader.read(log, o));
        Assert.contains(e.getMessage(), "is a symbolic link");
        IOException e2 = Assert.throwsType(IOException.class,
                () -> TailReader.read(log, o, false, Duration.ofSeconds(2)));
        Assert.contains(e2.getMessage(), "is a symbolic link");
        Assert.eq(List.of("secret"), TailReader.read(log, o, true, Duration.ofSeconds(2)).lines());
    }

    @Test
    public void globSkipsSymlinkedFilesUnlessFollowed() throws Exception {
        Path real = Temp.file(dir, "logs/real.log", "real\n");
        Path secret = Temp.file(dir, "secret.txt", "secret\n");
        Path linked = dir.resolve("logs").resolve("linked.log");
        link(linked, secret);
        Assert.eq(List.of(real), PathResolver.resolve("logs/*.log", dir, true, 10, false, false));
        List<Path> followed = PathResolver.resolve("logs/*.log", dir, true, 10, false, true);
        Assert.isTrue(followed.contains(real) && followed.contains(linked), "both with follow: " + followed);

        SourceSnapshot s = Scanner.scan(source("logs/*.log", false), null);
        Assert.eq(Status.OK, s.status());
        Assert.eq(1, s.fileCount());
        Assert.eq(List.of("real"), s.files().get(0).lines());
    }

    @Test
    public void symlinkedBaseDirectoryIsResolved() throws Exception {
        Path target = Temp.file(dir, "releases/v2/logs/app.log", "from v2\n");
        Path current = dir.resolve("current");
        link(current, dir.resolve("releases").resolve("v2"));
        for (boolean follow : new boolean[] {false, true}) {
            List<Path> found = PathResolver.resolve("current/logs/*.log", dir, true, 10, false, follow);
            Assert.eq(List.of(current.resolve("logs").resolve("app.log")), found, "follow=" + follow);
        }
        // the base itself is a link
        List<Path> direct = PathResolver.resolve(current + "/**/*.log", dir, true, 10, false, false);
        Assert.eq(1, direct.size());
        Assert.eq(Files.readString(target), Files.readString(direct.get(0)));
        // parent directories of a literal path are followed normally
        Assert.eq(List.of(current.resolve("logs").resolve("app.log")),
                PathResolver.resolve("current/logs/app.log", dir, false, 10, false, false));
        SourceSnapshot s = Scanner.scan(source("current/logs/app.log", false), null);
        Assert.eq(Status.OK, s.status());
        Assert.eq(List.of("from v2"), s.files().get(0).lines());
    }

    @Test
    public void symlinkedSubdirectoriesAreNeverWalked() throws Exception {
        Path real = Temp.file(dir, "logs/a.log", "a\n");
        Temp.file(dir, "elsewhere/secret.log", "secret\n");
        link(dir.resolve("logs").resolve("sub"), dir.resolve("elsewhere"));
        for (boolean follow : new boolean[] {false, true}) {
            Assert.eq(List.of(real), PathResolver.resolve("logs/**/*.log", dir, true, 50, false, follow),
                    "follow=" + follow);
        }
    }

    @Test
    public void swapToSymlinkBetweenScansIsRefused() throws Exception {
        Path log = Temp.file(dir, "app.log", "honest line\n");
        Path secret = Temp.file(dir, "secret.txt", "secret\n");
        SourceConfig src = source("app.log", false);
        Assert.eq(Status.OK, Scanner.scan(src, null).status());
        Files.delete(log);
        link(log, secret);
        SourceSnapshot after = Scanner.scan(src, null);
        Assert.eq(Status.ERROR, after.status());
        Assert.contains(after.error(), "is a symbolic link");
        Assert.eq(0, after.lineCount());
    }
}
