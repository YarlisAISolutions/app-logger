'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { checkEntries, checkLinks, tarProgram } = require('../lib/archive');
const { LauncherError } = require('../lib/errors');
const { tempDir, removeDir, WINDOWS } = require('../test-support/release');

test('a release archive listing is accepted and names its top directory', () => {
  const names = [
    'applogger-0.1.0-linux-x64/',
    'applogger-0.1.0-linux-x64/bin/',
    'applogger-0.1.0-linux-x64/bin/applogger',
    'applogger-0.1.0-linux-x64/lib/applogger.jar',
    'applogger-0.1.0-linux-x64/runtime/legal/java.base/LICENSE',
    '',
  ];
  assert.equal(checkEntries(names), 'applogger-0.1.0-linux-x64');
  assert.equal(checkEntries(['./applogger-0.1.0-linux-x64/', './applogger-0.1.0-linux-x64/bin/applogger']), 'applogger-0.1.0-linux-x64');
  assert.equal(checkEntries(['applogger-0.1.0-windows-x64\\bin\\applogger.bat']), 'applogger-0.1.0-windows-x64');
});

test('entries that would land outside the target directory are refused', () => {
  const top = 'applogger-0.1.0-linux-x64/';
  for (const [names, expected] of [
    [[top, '/etc/passwd'], /absolute path/],
    [[top, 'C:\\Windows\\evil.dll'], /absolute path/],
    [[top, 'c:/Windows/evil.dll'], /absolute path/],
    [[top, '\\\\server\\share\\evil'], /absolute path/],
    [[top, 'applogger-0.1.0-linux-x64/../../evil'], /'\.\.'/],
    [[top, '../evil'], /'\.\.'/],
    [[top, 'applogger-0.1.0-linux-x64\\..\\..\\evil'], /'\.\.'/],
    [[top, 'other/file'], /more than one top directory/],
    [['evil/file'], /unexpected archive layout \(found: evil\)/],
    [[''], /the archive is empty/],
  ]) {
    assert.throws(() => checkEntries(names), (error) => error instanceof LauncherError && expected.test(error.message), names.join(' | '));
  }
});

test('a symbolic link that leaves the unpacked directory is refused', { skip: WINDOWS && 'creating links needs a privilege on Windows' }, () => {
  const dir = tempDir();
  try {
    const good = path.join(dir, 'good');
    fs.mkdirSync(path.join(good, 'legal', 'java.base'), { recursive: true });
    fs.mkdirSync(path.join(good, 'legal', 'jdk.httpserver'), { recursive: true });
    fs.writeFileSync(path.join(good, 'legal', 'java.base', 'LICENSE'), 'text');
    fs.symlinkSync('../java.base/LICENSE', path.join(good, 'legal', 'jdk.httpserver', 'LICENSE'));
    checkLinks(good);

    for (const target of ['../../outside', '/etc/passwd']) {
      const bad = path.join(dir, `bad-${path.basename(target)}`);
      fs.mkdirSync(path.join(bad, 'sub'), { recursive: true });
      fs.symlinkSync(target, path.join(bad, 'sub', 'link'));
      assert.throws(() => checkLinks(bad), (error) => error instanceof LauncherError && /points outside/.test(error.message), target);
    }
  } finally {
    removeDir(dir);
  }
});

test('Windows uses the tar that ships with Windows, by its full path', () => {
  assert.equal(tarProgram('linux', {}), 'tar');
  assert.equal(tarProgram('darwin', {}), 'tar');
  const program = tarProgram('win32', { SystemRoot: 'Z:\\NoSuchWindows' });
  assert.equal(program, 'tar', 'falls back to the PATH when System32\\tar.exe is not there');
});
