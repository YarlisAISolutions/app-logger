'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const { isVersion, isSha256, parseSums, findAsset, sha256OfFile, verifyFile, compareVersions } = require('../lib/checksums');
const { LauncherError } = require('../lib/errors');
const { tempDir, removeDir } = require('../test-support/release');

// Checksums are computed here, never written out as literals.
const hashOf = (text) => crypto.createHash('sha256').update(text).digest('hex');
const A = hashOf('a');
const B = hashOf('b');
const C = hashOf('c');
const linux = { os: 'linux', arch: 'x64', ext: '.tar.gz' };
const windows = { os: 'windows', arch: 'arm64', ext: '.zip' };

const SUMS = [
  `${A}  applogger-0.1.0-linux-arm64.tar.gz`,
  `${B}  applogger-0.1.0-linux-x64.tar.gz`,
  `${C.toUpperCase()} *applogger-0.1.0-windows-arm64.zip`,
  `${A}  applogger-0.1.0.jar`,
  '',
].join('\n');

test('versions and checksums are recognised by the installers\' rules', () => {
  for (const good of ['0.1.0', '10.20.30', '1.0.0-rc.1', '1.0.0+build.5']) {
    assert.equal(isVersion(good), true, good);
  }
  for (const bad of ['', '1.0', 'v1.0.0', '1.0.0 ', '1.0.0\n2.0.0', '../1.0.0', '1.0.0/x', undefined]) {
    assert.equal(isVersion(bad), false, String(bad));
  }
  assert.equal(isSha256(A), true);
  assert.equal(isSha256(A.toUpperCase()), true);
  assert.equal(isSha256(A.slice(1)), false);
  assert.equal(isSha256(`${A}\n`), false);
  assert.equal(isSha256(`${A.slice(0, 63)}g`), false);
});

test('SHA256SUMS is parsed: text and binary markers, CRLF, blank and short lines', () => {
  const entries = parseSums(`${A}  one.tar.gz\r\n${B} *two.zip\r\n\r\njust-one-field\n  ${C}   three four  \n`);
  assert.deepEqual(entries, [
    { hash: A, name: 'one.tar.gz' },
    { hash: B, name: 'two.zip' },
    { hash: C, name: 'three four' },
  ]);
});

test('the archive for this OS, CPU and version is found, with its checksum in lower case', () => {
  assert.deepEqual(findAsset(SUMS, linux, '0.1.0'), { asset: 'applogger-0.1.0-linux-x64.tar.gz', sha256: B });
  assert.deepEqual(findAsset(SUMS, windows, '0.1.0'), { asset: 'applogger-0.1.0-windows-arm64.zip', sha256: C });
});

test('a release without a build for this machine is refused', () => {
  assert.throws(
    () => findAsset(SUMS, { os: 'macos', arch: 'x64', ext: '.tar.gz' }, '0.1.0'),
    (error) => error instanceof LauncherError && /no build for macos-x64/.test(error.message),
  );
});

test('SHA256SUMS that lists another version, a malformed checksum or an odd name is refused', () => {
  assert.throws(() => findAsset(SUMS, linux, '0.2.0'), /asked for version 0\.2\.0 but SHA256SUMS lists 0\.1\.0/);
  assert.throws(() => findAsset(`${A.slice(2)}  applogger-0.1.0-linux-x64.tar.gz\n`, linux, '0.1.0'), /malformed checksum/);
  assert.throws(() => findAsset(`${A}  applogger-../../x-linux-x64.tar.gz\n`, linux, '0.1.0'), /unexpected file/);
  assert.throws(() => findAsset(`${A}  applogger--linux-x64.tar.gz\n`, linux, '0.1.0'), /no build for linux-x64/);
});

test('a file is verified against its checksum, and a changed file is refused', () => {
  const dir = tempDir();
  try {
    const file = path.join(dir, 'archive.bin');
    const content = crypto.randomBytes(3 * 1024 * 1024 + 17);
    fs.writeFileSync(file, content);
    const expected = crypto.createHash('sha256').update(content).digest('hex');
    assert.equal(sha256OfFile(file), expected);
    verifyFile(file, expected, 'archive.bin');
    verifyFile(file, expected.toUpperCase(), 'archive.bin');

    fs.appendFileSync(file, 'x');
    assert.throws(
      () => verifyFile(file, expected, 'archive.bin'),
      (error) =>
        error instanceof LauncherError &&
        /checksum mismatch for archive\.bin/.test(error.message) &&
        error.message.includes(`expected ${expected}`) &&
        /Nothing was installed/.test(error.message),
    );
  } finally {
    removeDir(dir);
  }
});

test('versions compare by number, and a pre-release is older than its release', () => {
  assert.equal(compareVersions('0.1.0', '0.1.0'), 0);
  assert.ok(compareVersions('0.10.0', '0.9.0') > 0);
  assert.ok(compareVersions('0.1.0', '0.1.1') < 0);
  assert.ok(compareVersions('2.0.0', '1.9.9') > 0);
  assert.ok(compareVersions('1.0.0', '1.0.0-rc.1') > 0);
  assert.ok(compareVersions('1.0.0-rc.1', '1.0.0') < 0);
  assert.ok(compareVersions('1.0.0-rc.2', '1.0.0-rc.1') > 0);
  assert.ok(compareVersions('1.0.0-rc.10', '1.0.0-rc.9') > 0);
  assert.ok(compareVersions('1.0.0-rc.1', '1.0.0-rc.1.1') < 0);
});
