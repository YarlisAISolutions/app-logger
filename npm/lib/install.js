/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
'use strict';

const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawnSync } = require('node:child_process');
const { envHint } = require('./envhint');
const { LauncherError, RELEASES_URL, INSTALL_DOCS_URL } = require('./errors');
const { isVersion, findAsset, verifyFile, compareVersions } = require('./checksums');
const { detectTarget } = require('./platform');
const { SourceError, parseBase, fetchTo } = require('./source');
const { unpack } = require('./archive');
const { launchSpec } = require('./run');

/** Remembers which version an install directory holds, so later runs need not ask it. */
const MARKER = '.applogger-npx.json';
const SUMS_MAX_BYTES = 1024 * 1024;
const ARCHIVE_MAX_BYTES = 1024 * 1024 * 1024;

// Work to undo when the process is interrupted in the middle of an install.
const cleanups = new Set();

function runCleanups() {
  for (const cleanup of [...cleanups]) {
    try {
      cleanup();
    } catch {
      // best effort: the process is ending
    }
  }
}

/**
 * The install directory install.sh and install.ps1 use by default:
 * ~/.local/share/applogger, and %LOCALAPPDATA%\Programs\AppLogger on Windows.
 */
function defaultInstallDir({ platform, env, homedir }) {
  if (platform === 'win32') {
    if (!env.LOCALAPPDATA) {
      throw new LauncherError('LOCALAPPDATA is not set; set APPLOGGER_INSTALL_DIR to the install folder');
    }
    return path.win32.join(env.LOCALAPPDATA, 'Programs', 'AppLogger');
  }
  const home = env.HOME || homedir;
  if (!home) {
    throw new LauncherError('HOME is not set; set APPLOGGER_INSTALL_DIR to the install directory');
  }
  return path.join(home, '.local', 'share', 'applogger');
}

/** An absolute path with the links in its existing part resolved; the rest as given. */
function canonical(dir) {
  let existing = path.resolve(dir);
  const rest = [];
  while (!fs.existsSync(existing)) {
    const parent = path.dirname(existing);
    if (parent === existing) {
      break;
    }
    rest.unshift(path.basename(existing));
    existing = parent;
  }
  try {
    existing = fs.realpathSync(existing);
  } catch {
    // keep the spelling that was given
  }
  return path.join(existing, ...rest);
}

function samePath(a, b, platform) {
  const strip = (p) => (p.length > 1 ? p.replace(/[\\/]+$/, '') : p);
  return platform === 'win32' ? strip(a).toLowerCase() === strip(b).toLowerCase() : strip(a) === strip(b);
}

/** Version, install directory and release source, from the installers' environment variables. */
function resolveSettings({ env, platform, homedir, packageVersion }) {
  let version = (env.APPLOGGER_VERSION || '').trim();
  const pinned = version !== '';
  if (pinned) {
    version = version.replace(/^v/, '');
    if (!isVersion(version)) {
      throw new LauncherError(`'${version}' is not a version like 0.1.0 (APPLOGGER_VERSION)`);
    }
  } else {
    version = packageVersion;
  }

  const dir = canonical(env.APPLOGGER_INSTALL_DIR || defaultInstallDir({ platform, env, homedir }));
  const own = [env.HOME || homedir];
  if (platform === 'win32') {
    own.push(env.USERPROFILE, env.LOCALAPPDATA, env.APPDATA, env.ProgramFiles, env.SystemRoot);
  }
  const refused = own.filter(Boolean).some((p) => samePath(canonical(p), dir, platform));
  if (refused || path.dirname(dir) === dir) {
    throw new LauncherError(`refusing to install into '${dir}': choose a directory of its own (APPLOGGER_INSTALL_DIR)`);
  }
  return { version, pinned, dir, base: parseBase(env.APPLOGGER_BASE_URL) };
}

function launcherName(platform) {
  return platform === 'win32' ? 'applogger.bat' : 'applogger';
}

/** 'absent', 'empty' or 'applogger'; throws for anything that is not ours to replace. */
function inspectDir(dir, platform) {
  let stat;
  try {
    stat = fs.statSync(dir);
  } catch (error) {
    if (error.code === 'ENOENT') {
      return 'absent';
    }
    throw new LauncherError(`cannot read ${dir}: ${error.message}`);
  }
  if (!stat.isDirectory()) {
    throw new LauncherError(`${dir} exists and is not a directory`);
  }
  if (fs.existsSync(path.join(dir, 'lib', 'applogger.jar'))) {
    if (!fs.existsSync(path.join(dir, 'bin', launcherName(platform)))) {
      throw new LauncherError(`${dir} holds an App Logger without bin/${launcherName(platform)}; remove it and run again`);
    }
    return 'applogger';
  }
  if (fs.readdirSync(dir).length > 0) {
    throw new LauncherError(
      `${dir} exists and is not an App Logger installation; set APPLOGGER_INSTALL_DIR to another directory`,
    );
  }
  return 'empty';
}

/** Runs '<dir>/bin/applogger version' and returns { ok, version, output }. */
function probeVersion(dir, { platform, env }) {
  const spec = launchSpec(dir, ['version'], { platform, env });
  const result = spawnSync(spec.command, spec.args, {
    ...spec.options,
    env,
    encoding: 'utf8',
    stdio: ['ignore', 'pipe', 'pipe'],
    windowsHide: true,
  });
  const output = `${result.stdout || ''}${result.stderr || ''}${result.error ? result.error.message : ''}`;
  const match = /^App Logger\s+(\S+)/m.exec(result.stdout || '');
  return { ok: result.status === 0, version: match ? match[1] : null, output: output.trim() };
}

function jarStamp(dir) {
  const stat = fs.statSync(path.join(dir, 'lib', 'applogger.jar'));
  return { size: stat.size, mtimeMs: Math.round(stat.mtimeMs) };
}

function writeMarker(dir, version) {
  try {
    const body = JSON.stringify({ version, jar: jarStamp(dir) }, null, 2);
    fs.writeFileSync(path.join(dir, MARKER), `${body}\n`);
  } catch {
    // The marker only saves time; a read-only install directory still works.
  }
}

/**
 * The version in an existing install directory, or null when it cannot be told.
 * The marker is trusted while the JAR it describes is unchanged. Without one (the
 * directory was installed by install.sh or install.ps1, or upgraded by them since),
 * App Logger itself is asked once and the answer is remembered.
 */
function installedVersion(dir, { platform, env }) {
  try {
    const marker = JSON.parse(fs.readFileSync(path.join(dir, MARKER), 'utf8'));
    const stamp = jarStamp(dir);
    if (isVersion(marker.version) && marker.jar && marker.jar.size === stamp.size && marker.jar.mtimeMs === stamp.mtimeMs) {
      return marker.version;
    }
  } catch {
    // no marker, or not readable: ask App Logger
  }
  const probe = probeVersion(dir, { platform, env });
  if (!probe.ok || !isVersion(probe.version)) {
    return null;
  }
  writeMarker(dir, probe.version);
  return probe.version;
}

function removeDir(dir) {
  fs.rmSync(dir, { recursive: true, force: true, maxRetries: 3, retryDelay: 100 });
}

/**
 * fs.renameSync, tried again for a second on Windows, where a virus scanner or the search
 * indexer can hold a freshly written folder for a moment.
 */
function rename(from, to, platform) {
  const attempts = platform === 'win32' ? 10 : 1;
  for (let attempt = 1; ; attempt++) {
    try {
      fs.renameSync(from, to);
      return;
    } catch (error) {
      if (attempt >= attempts || !['EPERM', 'EBUSY', 'EACCES'].includes(error.code)) {
        throw error;
      }
      Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, 100);
    }
  }
}

function describeSourceError(error, settings, what) {
  if (!(error instanceof SourceError)) {
    return error;
  }
  if (error.code === 'NOT_FOUND') {
    return new LauncherError(
      `there is no App Logger ${settings.version} release to download.\n` +
        `  Looked for ${error.location} (${error.detail}).\n` +
        `  Version ${settings.version} is not published. Published releases:\n` +
        `    ${RELEASES_URL}\n` +
        '  To install one of them, set APPLOGGER_VERSION. Nothing was installed.\n' +
        `  Other ways to install: ${INSTALL_DOCS_URL}`,
    );
  }
  if (error.code === 'NETWORK') {
    return new LauncherError(
      `could not download ${what}: no connection to ${error.location}\n` +
        `  ${error.detail}\n` +
        '  Check the network connection. Behind a proxy, recent Node.js versions use HTTPS_PROXY when\n' +
        '  NODE_USE_ENV_PROXY=1 is set. APPLOGGER_BASE_URL can name an https mirror or a local directory.\n' +
        '  Nothing was installed.',
    );
  }
  return new LauncherError(`could not download ${what}: ${error.location}\n  ${error.detail}\n  Nothing was installed.`);
}

/**
 * Downloads, verifies and unpacks the release into settings.dir. `upgrade` says that the
 * directory holds another version, which is replaced; its conf/applogger.conf is kept.
 */
async function install(settings, upgrade, { platform, arch, env, homedir, log, print = (text) => process.stderr.write(`${text}\n`) }) {
  const target = detectTarget({ platform, arch, env });
  const { version, dir, base } = settings;
  const parent = path.dirname(dir);
  let tmp = null;
  let stage = null;
  let previous = null;

  const cleanup = () => {
    // An upgrade that stops between "old version moved aside" and "new version in place"
    // must not lose the old version: put it back, and if that fails, keep it and say where.
    if (previous && fs.existsSync(previous)) {
      if (!fs.existsSync(dir)) {
        try {
          fs.renameSync(previous, dir);
        } catch {
          log(`the previous installation was kept in ${previous}; move it back to ${dir}`);
          stage = null;
        }
      } else if (!fs.existsSync(path.join(dir, 'lib', 'applogger.jar'))) {
        log(`the previous installation was kept in ${previous}; ${dir} is incomplete`);
        stage = null;
      }
    }
    previous = null;
    for (const leftover of [stage, tmp]) {
      if (leftover) {
        try {
          removeDir(leftover);
        } catch {
          log(`could not remove ${leftover}`);
        }
      }
    }
    stage = null;
    tmp = null;
  };
  cleanups.add(cleanup);

  try {
    tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'applogger-npx-'));
    const tag = `v${version}`;

    // ---- SHA256SUMS first: it names the archive and its checksum
    const sumsFile = path.join(tmp, 'SHA256SUMS');
    try {
      await fetchTo(base, ['download', tag, 'SHA256SUMS'], sumsFile, { maxBytes: SUMS_MAX_BYTES });
    } catch (error) {
      throw describeSourceError(error, settings, 'the checksums');
    }
    const { asset, sha256 } = findAsset(fs.readFileSync(sumsFile, 'utf8'), target, version);

    log(`installing App Logger ${version} for ${target.os}-${target.arch} into ${dir}`);
    const file = path.join(tmp, asset);
    try {
      await fetchTo(base, ['download', tag, asset], file, { maxBytes: ARCHIVE_MAX_BYTES });
    } catch (error) {
      throw describeSourceError(error, settings, asset);
    }
    verifyFile(file, sha256, asset);
    log('checksum verified (SHA-256)');

    // ---- unpack next to the install directory, so the final move is a rename
    fs.mkdirSync(parent, { recursive: true });
    stage = fs.mkdtempSync(path.join(parent, '.applogger-install.'));
    const unpacked = unpack(file, stage, { platform, env });
    const launcher = path.join(unpacked, 'bin', launcherName(platform));
    if (!fs.existsSync(launcher) || !fs.existsSync(path.join(unpacked, 'lib', 'applogger.jar'))) {
      throw new LauncherError(
        `unexpected archive layout: ${path.basename(unpacked)} has no bin/${launcherName(platform)} and lib/applogger.jar`,
      );
    }

    // ---- it must run here before it replaces anything
    const probe = probeVersion(unpacked, { platform, env });
    if (!probe.ok) {
      throw new LauncherError(`the downloaded App Logger does not run on this machine:\n${probe.output}`);
    }
    const installed = isVersion(probe.version) ? probe.version : version;

    // ---- put it in place
    if (upgrade) {
      const oldConf = path.join(dir, 'conf', 'applogger.conf');
      const newConf = path.join(unpacked, 'conf', 'applogger.conf');
      if (fs.existsSync(oldConf) && !fs.existsSync(newConf)) {
        fs.mkdirSync(path.dirname(newConf), { recursive: true });
        fs.copyFileSync(oldConf, newConf);
      }
      const aside = path.join(stage, 'previous');
      try {
        rename(dir, aside, platform);
      } catch (error) {
        throw new LauncherError(
          `App Logger in ${dir} could not be replaced; it may be in use.\n` +
            `  Stop it first ('"${path.join(dir, 'bin', launcherName(platform))}" service stop', or close the window\n` +
            '  that runs it), then run this again.\n' +
            `  ${error.message}`,
        );
      }
      previous = aside;
      try {
        rename(unpacked, dir, platform);
      } catch (error) {
        throw new LauncherError(
          `could not move the new version into ${dir}; the previous version is kept.\n  ${error.message}`,
        );
      }
      previous = null;
    } else {
      try {
        if (fs.existsSync(dir)) {
          fs.rmdirSync(dir); // empty: checked by the caller; fails if it is not
        }
        rename(unpacked, dir, platform);
      } catch (error) {
        // Another run may have installed it in the meantime: then use that one.
        const there = fs.existsSync(path.join(dir, 'lib', 'applogger.jar'));
        if (!there || installedVersion(dir, { platform, env }) !== installed) {
          throw new LauncherError(`could not move App Logger into ${dir}: ${error.message}`);
        }
      }
    }
    writeMarker(dir, installed);
    log(`App Logger ${installed} is installed in ${dir}`);
    if (upgrade) {
      log("if App Logger runs as a service, restart it to use the new version: 'applogger service restart'");
    } else if (!env.CI) {
      // Not in CI logs: nobody pastes it there, and the token line looks like a leaked secret.
      try {
        // Printed without the launcher's prefix, so the lines can be copied as they are.
        const [heading, ...lines] = envHint({ dir, platform, env, homedir });
        log(heading);
        for (const line of lines) {
          print(line);
        }
      } catch {
        // Only a hint: App Logger is installed, so run it.
      }
    }
    return installed;
  } finally {
    cleanup();
    cleanups.delete(cleanup);
  }
}

/**
 * Makes sure settings.dir holds App Logger and returns { dir, version }.
 *
 * An existing install is used as it is when it holds the wanted version. It is also
 * kept when it is newer and no version was asked for with APPLOGGER_VERSION: an older
 * copy of this package in the npx cache never downgrades an install.
 */
async function ensureInstalled(settings, context) {
  const { platform, env } = context;
  const state = inspectDir(settings.dir, platform);
  if (state === 'applogger') {
    const current = installedVersion(settings.dir, { platform, env });
    if (current === settings.version) {
      return { dir: settings.dir, version: current };
    }
    if (current && !settings.pinned && compareVersions(current, settings.version) > 0) {
      return { dir: settings.dir, version: current };
    }
    context.log(
      current
        ? `replacing App Logger ${current} in ${settings.dir} with ${settings.version}`
        : `App Logger in ${settings.dir} does not run; installing ${settings.version} over it`,
    );
    try {
      const installed = await install(settings, true, context);
      return { dir: settings.dir, version: installed };
    } catch (error) {
      // A working install is never held hostage by a failed upgrade (in use, offline,
      // no such release): otherwise 'service stop' could not run to free it.
      if (!(error instanceof LauncherError) || !current || settings.pinned) {
        throw error;
      }
      if (!fs.existsSync(path.join(settings.dir, 'lib', 'applogger.jar'))) {
        throw error; // the previous version could not be put back: nothing to run
      }
      context.log(`could not upgrade to ${settings.version}; using the installed ${current}.`);
      context.log(error.message);
      return { dir: settings.dir, version: current };
    }
  }
  const installed = await install(settings, false, context);
  return { dir: settings.dir, version: installed };
}

module.exports = {
  MARKER,
  defaultInstallDir,
  resolveSettings,
  inspectDir,
  installedVersion,
  ensureInstalled,
  runCleanups,
};
