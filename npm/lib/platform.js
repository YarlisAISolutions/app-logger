/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
'use strict';

const fs = require('node:fs');
const { execFileSync } = require('node:child_process');
const { LauncherError, INSTALL_DOCS_URL } = require('./errors');

const PLAIN_JAR = `With Java 17 or newer you can run the plain JAR instead:\n  ${INSTALL_DOCS_URL}`;

/**
 * Maps this machine to a release archive, the way install.sh and install.ps1 do.
 * Returns { os, arch, ext } where the archive is applogger-<version>-<os>-<arch><ext>.
 *
 * `probes` exists for tests: appleSilicon() and musl() answer what cannot be read from
 * platform and arch alone.
 */
function detectTarget({ platform, arch, env, probes = defaultProbes }) {
  let os;
  if (platform === 'linux') {
    os = 'linux';
  } else if (platform === 'darwin') {
    os = 'macos';
  } else if (platform === 'win32') {
    os = 'windows';
  } else {
    throw new LauncherError(`no bundled build for this operating system (${platform}). ${PLAIN_JAR}`);
  }

  let cpu;
  if (arch === 'arm64') {
    cpu = 'arm64';
  } else if (arch === 'x64') {
    cpu = 'x64';
    // Node for x64 also runs on Arm machines (Rosetta, Windows emulation): install the
    // native build there, as the installers do.
    if (os === 'macos' && probes.appleSilicon()) {
      cpu = 'arm64';
    } else if (os === 'windows' && windowsIsArm64(env)) {
      cpu = 'arm64';
    }
  } else if (os === 'windows' && arch === 'ia32' && windows64(env)) {
    // 32-bit Node on 64-bit Windows: install the machine's build, as install.ps1 does.
    cpu = windowsIsArm64(env) ? 'arm64' : 'x64';
  } else {
    throw new LauncherError(`no bundled build for the ${arch} processor. ${PLAIN_JAR}`);
  }

  if (os === 'linux' && probes.musl()) {
    throw new LauncherError(
      'this system uses musl libc (Alpine); the bundled Java runtime needs glibc.\n' +
        '  Install Java 17 or newer (apk add openjdk17-jre-headless) and run the plain JAR:\n' +
        `  ${INSTALL_DOCS_URL}`,
    );
  }
  return { os, arch: cpu, ext: os === 'windows' ? '.zip' : '.tar.gz' };
}

/** True for a 32-bit process on 64-bit Windows (WOW64 sets PROCESSOR_ARCHITEW6432). */
function windows64(env) {
  const value = (env.PROCESSOR_ARCHITEW6432 || '').toUpperCase();
  return value === 'AMD64' || value === 'ARM64';
}

function windowsIsArm64(env) {
  const value = env.PROCESSOR_ARCHITEW6432 || env.PROCESSOR_ARCHITECTURE || '';
  return value.toUpperCase() === 'ARM64';
}

const defaultProbes = {
  appleSilicon() {
    try {
      const out = execFileSync('/usr/sbin/sysctl', ['-n', 'hw.optional.arm64'], {
        encoding: 'utf8',
        stdio: ['ignore', 'pipe', 'ignore'],
      });
      return out.trim() === '1';
    } catch {
      return false;
    }
  },
  musl() {
    if (fs.existsSync('/etc/alpine-release')) {
      return true;
    }
    try {
      // The report names the glibc version only when Node itself is linked against glibc.
      if (process.report && 'excludeNetwork' in process.report) {
        process.report.excludeNetwork = true;
      }
      const header = process.report.getReport().header;
      return !header.glibcVersionRuntime;
    } catch {
      return false;
    }
  },
};

module.exports = { detectTarget };
