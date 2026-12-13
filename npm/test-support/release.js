/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
'use strict';

// Test support: builds a tiny stand-in for an App Logger release in a local directory
// laid out like the GitHub releases page, and runs the launcher against it. No network.

const crypto = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { execFileSync, spawnSync } = require('node:child_process');
const { detectTarget } = require('../lib/platform');
const { tarProgram } = require('../lib/archive');

const BIN = path.resolve(__dirname, '..', 'bin', 'applogger.js');
const WINDOWS = process.platform === 'win32';

/** The archive this machine installs: { os, arch, ext }. */
function hostTarget() {
  return detectTarget({ platform: process.platform, arch: process.arch, env: process.env });
}

/** A new temporary directory whose path contains a space. */
function tempDir() {
  return fs.realpathSync(fs.mkdtempSync(path.join(os.tmpdir(), 'applogger npx test-')));
}

function removeDir(dir) {
  fs.rmSync(dir, { recursive: true, force: true, maxRetries: 5, retryDelay: 100 });
}

function sha256(file) {
  return crypto.createHash('sha256').update(fs.readFileSync(file)).digest('hex');
}

// What the stand-in "App Logger" does. It is started by bin/applogger (sh) or
// bin\applogger.bat, which hand their arguments on the way the real launchers do.
const FAKE_APP = `'use strict';
const args = process.argv.slice(2);
const VERSION = '__VERSION__';
if (args[0] === 'version') {
  console.log('App Logger ' + VERSION);
  console.log('Java 0 (stand-in)');
} else if (args[0] === 'exit') {
  process.exit(Number(args[1]));
} else if (args[0] === 'die') {
  process.kill(process.pid, args[1]);
  setInterval(() => {}, 1000);
} else if (args[0] === 'wait') {
  const delay = Number(args[1] || 0);
  let exiting = false;
  for (const signal of ['SIGINT', 'SIGTERM', 'SIGHUP']) {
    process.on(signal, () => {
      console.log('got ' + signal);
      if (!exiting) {
        exiting = true;
        const code = signal === 'SIGINT' ? 41 : signal === 'SIGTERM' ? 42 : 43;
        if (delay > 0) {
          setTimeout(() => process.exit(code), delay);
        } else {
          process.exit(code);
        }
      }
    });
  }
  console.log('ready');
  setInterval(() => {}, 1000);
} else if (args[0] === 'stdin') {
  process.stdin.pipe(process.stdout);
} else {
  console.log(JSON.stringify({ version: VERSION, args }));
}
`;

/**
 * Adds release `version` to the release directory `base`:
 * base/download/v<version>/applogger-<version>-<os>-<arch>.tar.gz (.zip on Windows) and
 * SHA256SUMS. Options: corrupt (the archive does not match its checksum), brokenApp (the
 * stand-in fails to run), omitAsset (SHA256SUMS lists no archive for this machine).
 */
function addRelease(base, version, options = {}) {
  const target = hostTarget();
  const top = `applogger-${version}-${target.os}-${target.arch}`;
  const asset = `${top}${target.ext}`;
  const releaseDir = path.join(base, 'download', `v${version}`);
  fs.mkdirSync(releaseDir, { recursive: true });

  const work = tempDir();
  try {
    const tree = path.join(work, top);
    fs.mkdirSync(path.join(tree, 'bin'), { recursive: true });
    fs.mkdirSync(path.join(tree, 'lib'), { recursive: true });
    fs.mkdirSync(path.join(tree, 'conf'), { recursive: true });
    fs.writeFileSync(path.join(tree, 'lib', 'applogger.jar'), `not a real jar ${version}\n`);
    fs.writeFileSync(path.join(tree, 'conf', 'applogger.conf.example'), '# example\n');
    const app = options.brokenApp ? 'process.stderr.write("stand-in: cannot run here\\n"); process.exit(9);\n' : FAKE_APP;
    fs.writeFileSync(path.join(tree, 'lib', 'fake.js'), app.replace('__VERSION__', version));
    if (WINDOWS) {
      const bat = `@echo off\r\n"${process.execPath}" "%~dp0..\\lib\\fake.js" %*\r\nexit /b %ERRORLEVEL%\r\n`;
      fs.writeFileSync(path.join(tree, 'bin', 'applogger.bat'), bat);
    } else {
      const sh = `#!/bin/sh\nexec "${process.execPath}" "$(dirname "$0")/../lib/fake.js" "$@"\n`;
      fs.writeFileSync(path.join(tree, 'bin', 'applogger'), sh, { mode: 0o755 });
      fs.chmodSync(path.join(tree, 'bin', 'applogger'), 0o755);
    }
    const tar = tarProgram(process.platform, process.env);
    const flags = WINDOWS ? ['-a', '-cf'] : ['-czf'];
    execFileSync(tar, [...flags, asset, top], { cwd: work, stdio: ['ignore', 'ignore', 'inherit'] });
    fs.copyFileSync(path.join(work, asset), path.join(releaseDir, asset));
  } finally {
    removeDir(work);
  }

  const file = path.join(releaseDir, asset);
  const hash = sha256(file);
  if (options.corrupt) {
    fs.appendFileSync(file, 'changed after the checksum was written');
  }
  const other = crypto.createHash('sha256').update('another file').digest('hex');
  const lines = [
    `${other}  applogger-${version}-plan9-x64.tar.gz`,
    `${other}  applogger-${version}.jar`,
  ];
  if (!options.omitAsset) {
    lines.splice(1, 0, `${hash}  ${asset}`);
  }
  fs.writeFileSync(path.join(releaseDir, 'SHA256SUMS'), `${lines.join('\n')}\n`);
  return { asset, file, hash };
}

/**
 * A sandbox for one test: a release directory, a home directory and an install
 * directory, all temporary. launch(args, env) runs the real launcher in it.
 */
function sandbox() {
  const root = tempDir();
  const base = path.join(root, 'releases');
  const home = path.join(root, 'home dir');
  const dir = path.join(root, 'install dir', 'applogger');
  fs.mkdirSync(base, { recursive: true });
  fs.mkdirSync(home, { recursive: true });

  const env = {};
  for (const [key, value] of Object.entries(process.env)) {
    if (!/^APPLOGGER_/i.test(key)) {
      env[key] = value;
    }
  }
  // Nothing may reach the real home directory.
  env.HOME = home;
  env.USERPROFILE = home;
  env.LOCALAPPDATA = path.join(home, 'AppData', 'Local');
  env.APPDATA = path.join(home, 'AppData', 'Roaming');
  env.APPLOGGER_BASE_URL = base;
  env.APPLOGGER_INSTALL_DIR = dir;

  return {
    root,
    base,
    home,
    dir,
    env,
    launch(args, extra = {}, options = {}) {
      return spawnSync(process.execPath, [BIN, ...args], {
        env: { ...env, ...extra },
        encoding: 'utf8',
        timeout: 120_000,
        ...options,
      });
    },
    /** Names next to the install directory that an interrupted install would leave. */
    leftovers() {
      const parent = path.dirname(dir);
      if (!fs.existsSync(parent)) {
        return [];
      }
      return fs.readdirSync(parent).filter((name) => name.startsWith('.applogger-install.'));
    },
    remove() {
      removeDir(root);
    },
  };
}

module.exports = { BIN, WINDOWS, hostTarget, tempDir, removeDir, sha256, addRelease, sandbox };
