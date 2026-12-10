/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
package com.yarlis.applogger.util;

import com.yarlis.applogger.testkit.Assert;
import com.yarlis.applogger.testkit.Assume;
import com.yarlis.applogger.testkit.Temp;
import com.yarlis.applogger.testkit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

public class PrivateFilesTest {

    @Test
    public void writesContent() throws Exception {
        Path file = Temp.dir().resolve("applogger.conf");
        PrivateFiles.write(file, "token = secret-value\n".getBytes(StandardCharsets.UTF_8));
        Assert.eq("token = secret-value\n", Files.readString(file));
        PrivateFiles.write(file, "replaced\n".getBytes(StandardCharsets.UTF_8));
        Assert.eq("replaced\n", Files.readString(file));
    }

    @Test
    public void newFileIsOwnerOnlyOnPosix() throws Exception {
        Path file = Temp.dir().resolve("applogger.conf");
        Assume.that(PrivateFiles.supportsPosix(file), "POSIX file permissions");
        PrivateFiles.write(file, "x".getBytes(StandardCharsets.UTF_8));
        Assert.eq("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
    }

    @Test
    public void refusesToWriteThroughASymbolicLink() throws Exception {
        Path dir = Temp.dir();
        Path target = Temp.file(dir, "victim.txt", "untouched");
        Path link = dir.resolve("applogger.conf");
        try {
            Files.createSymbolicLink(link, target);
        } catch (UnsupportedOperationException | java.io.IOException | SecurityException e) {
            Assume.skip("cannot create symbolic links here: " + e);
        }
        Assert.throwsType(java.io.IOException.class,
                () -> PrivateFiles.write(link, "token = secret".getBytes(StandardCharsets.UTF_8)));
        Assert.eq("untouched", Files.readString(target));
    }

    @Test
    public void existingWorldReadableFileIsTightened() throws Exception {
        Path file = Temp.file(Temp.dir(), "applogger.conf", "old");
        Assume.that(PrivateFiles.supportsPosix(file), "POSIX file permissions");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));
        PrivateFiles.write(file, "new".getBytes(StandardCharsets.UTF_8));
        Assert.eq("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        Assert.eq("new", Files.readString(file));
    }
}
