/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
'use strict';

const fs = require('node:fs');
const path = require('node:path');
const { execFileSync } = require('node:child_process');
const { LauncherError } = require('./errors');

/**
 * The system tar. On Windows this is the bsdtar that ships with Windows 10 and later
 * (it also reads .zip), named by its full path: a GNU tar from Git or MSYS earlier on the
 * PATH cannot read .zip and takes "C:\..." for a remote host.
 */
function tarProgram(platform, env) {
  if (platform === 'win32') {
    const root = env.SystemRoot || env.SYSTEMROOT || env.windir || 'C:\\Windows';
    const bundled = path.win32.join(root, 'System32', 'tar.exe');
    if (fs.existsSync(bundled)) {
      return bundled;
    }
  }
  return 'tar';
}

function runTar(tar, args, cwd, what) {
  try {
    return execFileSync(tar, args, {
      cwd,
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'pipe'],
      maxBuffer: 64 * 1024 * 1024,
      windowsHide: true,
    });
  } catch (error) {
    if (error.code === 'ENOENT') {
      throw new LauncherError(
        "the 'tar' program is needed to unpack App Logger but was not found.\n" +
          '  It is part of macOS, of every common Linux distribution and of Windows 10 (1803) and later.\n' +
          '  Install tar, or use another way to install: https://github.com/YarlisAISolutions/app-logger#quick-start',
      );
    }
    const detail = String(error.stderr || error.message || '').trim();
    throw new LauncherError(`could not ${what}:\n  ${detail.split(/\r?\n/).join('\n  ')}`);
  }
}

/**
 * Checks the entry names of an archive before anything is unpacked. Every entry must lie
 * inside one top directory named applogger-*; absolute names, drive letters and '..'
 * are refused. Returns the top directory's name.
 */
function checkEntries(names) {
  let top = null;
  for (const raw of names) {
    const name = raw.replace(/\\/g, '/').replace(/^(\.\/)+/, '');
    if (name === '' || name === '.') {
      continue;
    }
    if (name.startsWith('/') || /^[A-Za-z]:/.test(name) || name.includes('\0')) {
      throw new LauncherError(`refusing to unpack: the archive holds an absolute path (${raw})`);
    }
    const parts = name.split('/').filter((part) => part !== '');
    if (parts.includes('..')) {
      throw new LauncherError(`refusing to unpack: the archive holds a path with '..' (${raw})`);
    }
    if (top === null) {
      top = parts[0];
    } else if (parts[0] !== top) {
      throw new LauncherError(`unexpected archive layout: more than one top directory (${top}, ${parts[0]})`);
    }
  }
  if (top === null) {
    throw new LauncherError('unexpected archive layout: the archive is empty');
  }
  if (!top.startsWith('applogger-')) {
    throw new LauncherError(`unexpected archive layout (found: ${top})`);
  }
  return top;
}

/** After unpacking: no symbolic link may point outside the directory it was unpacked into. */
function checkLinks(root) {
  const realRoot = fs.realpathSync(root);
  const pending = [realRoot];
  while (pending.length > 0) {
    const dir = pending.pop();
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
      const full = path.join(dir, entry.name);
      if (entry.isSymbolicLink()) {
        const target = fs.readlinkSync(full);
        const resolved = path.resolve(dir, target);
        const relative = path.relative(realRoot, resolved);
        if (path.isAbsolute(target) || relative.startsWith('..') || path.isAbsolute(relative)) {
          throw new LauncherError(`refusing the archive: the link ${entry.name} points outside it (${target})`);
        }
      } else if (entry.isDirectory()) {
        pending.push(full);
      }
    }
  }
}

/**
 * Unpacks `file` into the existing, empty directory `stage` and returns the path of the
 * single applogger-* directory in it. tar runs in the archive's directory and is given
 * the bare file name, so no tar ever reads a ':' in a path as a remote host.
 */
function unpack(file, stage, { platform, env }) {
  const tar = tarProgram(platform, env);
  const cwd = path.dirname(file);
  const name = path.basename(file);
  const listing = runTar(tar, ['-tf', name], cwd, `read ${name}`);
  const top = checkEntries(listing.split(/\r?\n/));
  runTar(tar, ['-xf', name, '-C', stage], cwd, `unpack ${name}`);
  const found = fs.readdirSync(stage);
  if (found.length !== 1 || found[0] !== top) {
    throw new LauncherError(`unexpected archive layout (found: ${found.join(', ')})`);
  }
  const unpacked = path.join(stage, top);
  checkLinks(unpacked);
  return unpacked;
}

module.exports = { tarProgram, checkEntries, checkLinks, unpack };
