/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
'use strict';

const crypto = require('node:crypto');
const fs = require('node:fs');
const { LauncherError } = require('./errors');

// The same patterns as install.sh (is_version, is_sha256) and install.ps1.
const VERSION_PATTERN = /^[0-9]+\.[0-9]+\.[0-9]+([.+-][0-9A-Za-z.+-]*)?$/;
const SHA256_PATTERN = /^[0-9A-Fa-f]{64}$/;

function isVersion(value) {
  return typeof value === 'string' && VERSION_PATTERN.test(value);
}

function isSha256(value) {
  return typeof value === 'string' && SHA256_PATTERN.test(value);
}

/**
 * Parses the text of a SHA256SUMS file ("<hash>  <name>" or "<hash> *<name>" per line).
 * Lines that do not have two fields are skipped, as the installers skip them.
 */
function parseSums(text) {
  const entries = [];
  for (const raw of String(text).split(/\r?\n/)) {
    const line = raw.trim();
    const match = /^(\S+)\s+(.+)$/.exec(line);
    if (!match) {
      continue;
    }
    entries.push({ hash: match[1], name: match[2].replace(/^\*/, '') });
  }
  return entries;
}

/**
 * Finds the archive for `target` and `version` in SHA256SUMS.
 * Returns { asset, sha256 } (sha256 in lower case) or throws a LauncherError.
 */
function findAsset(sumsText, target, version) {
  const prefix = 'applogger-';
  const suffix = `-${target.os}-${target.arch}${target.ext}`;
  const entry = parseSums(sumsText).find(
    (e) => e.name.startsWith(prefix) && e.name.endsWith(suffix) && e.name.length > prefix.length + suffix.length,
  );
  if (!entry) {
    throw new LauncherError(
      `release ${version} has no build for ${target.os}-${target.arch} (looked for *${suffix} in SHA256SUMS)`,
    );
  }
  if (!isSha256(entry.hash)) {
    throw new LauncherError(`SHA256SUMS holds a malformed checksum for ${entry.name}`);
  }
  const found = entry.name.slice(prefix.length, entry.name.length - suffix.length);
  // The name comes from a downloaded file: accept only what a release name can be.
  if (!isVersion(found)) {
    throw new LauncherError(`SHA256SUMS names an unexpected file: ${entry.name}`);
  }
  if (found !== version) {
    throw new LauncherError(`asked for version ${version} but SHA256SUMS lists ${found}`);
  }
  return { asset: entry.name, sha256: entry.hash.toLowerCase() };
}

function sha256OfFile(file) {
  const hash = crypto.createHash('sha256');
  const fd = fs.openSync(file, 'r');
  try {
    const buffer = Buffer.allocUnsafe(1024 * 1024);
    for (;;) {
      const read = fs.readSync(fd, buffer, 0, buffer.length, null);
      if (read === 0) {
        break;
      }
      hash.update(buffer.subarray(0, read));
    }
  } finally {
    fs.closeSync(fd);
  }
  return hash.digest('hex');
}

/** Throws a LauncherError unless the file's SHA-256 is `expected`. */
function verifyFile(file, expected, name) {
  const actual = sha256OfFile(file);
  if (actual !== String(expected).toLowerCase()) {
    throw new LauncherError(
      `checksum mismatch for ${name}: the download is damaged or was changed. Nothing was installed.\n` +
        `  expected ${String(expected).toLowerCase()}\n` +
        `  actual   ${actual}`,
    );
  }
}

/** Positive when a is newer than b, negative when older, 0 when equal. */
function compareVersions(a, b) {
  const split = (v) => {
    const match = /^([0-9]+)\.([0-9]+)\.([0-9]+)(.*)$/.exec(v) || [v, '0', '0', '0', ''];
    return { numbers: [Number(match[1]), Number(match[2]), Number(match[3])], rest: match[4] };
  };
  const left = split(a);
  const right = split(b);
  for (let i = 0; i < 3; i++) {
    if (left.numbers[i] !== right.numbers[i]) {
      return left.numbers[i] - right.numbers[i];
    }
  }
  if (left.rest === right.rest) {
    return 0;
  }
  // 1.0.0 is newer than 1.0.0-rc.1
  const leftPre = left.rest.startsWith('-');
  const rightPre = right.rest.startsWith('-');
  if (leftPre !== rightPre) {
    return leftPre ? -1 : 1;
  }
  // Pre-release parts compare as in semver: numbers by value (rc.10 is newer than rc.9).
  const leftParts = left.rest.split(/[.+-]/);
  const rightParts = right.rest.split(/[.+-]/);
  for (let i = 0; i < Math.max(leftParts.length, rightParts.length); i++) {
    const l = leftParts[i];
    const r = rightParts[i];
    if (l === r) {
      continue;
    }
    if (l === undefined || r === undefined) {
      return l === undefined ? -1 : 1;
    }
    const numeric = /^[0-9]+$/;
    if (numeric.test(l) && numeric.test(r)) {
      return Number(l) - Number(r);
    }
    return l < r ? -1 : 1;
  }
  return 0;
}

module.exports = { isVersion, isSha256, parseSums, findAsset, sha256OfFile, verifyFile, compareVersions };
