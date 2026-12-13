'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const { detectTarget } = require('../lib/platform');
const { LauncherError } = require('../lib/errors');

const probes = (overrides = {}) => ({ appleSilicon: () => false, musl: () => false, ...overrides });
const target = (platform, arch, env = {}, p = probes()) => detectTarget({ platform, arch, env, probes: p });
const name = (t) => `applogger-0.1.0-${t.os}-${t.arch}${t.ext}`;

test('each supported platform maps to the archive the release publishes', () => {
  assert.equal(name(target('linux', 'x64')), 'applogger-0.1.0-linux-x64.tar.gz');
  assert.equal(name(target('linux', 'arm64')), 'applogger-0.1.0-linux-arm64.tar.gz');
  assert.equal(name(target('darwin', 'arm64')), 'applogger-0.1.0-macos-arm64.tar.gz');
  assert.equal(name(target('darwin', 'x64')), 'applogger-0.1.0-macos-x64.tar.gz');
  assert.equal(name(target('win32', 'x64')), 'applogger-0.1.0-windows-x64.zip');
  assert.equal(name(target('win32', 'arm64')), 'applogger-0.1.0-windows-arm64.zip');
});

test('an x64 Node on an Arm machine installs the arm64 build', () => {
  assert.equal(target('darwin', 'x64', {}, probes({ appleSilicon: () => true })).arch, 'arm64');
  assert.equal(target('win32', 'x64', { PROCESSOR_ARCHITECTURE: 'ARM64' }).arch, 'arm64');
  assert.equal(target('win32', 'x64', { PROCESSOR_ARCHITECTURE: 'x86', PROCESSOR_ARCHITEW6432: 'ARM64' }).arch, 'arm64');
  assert.equal(target('win32', 'x64', { PROCESSOR_ARCHITECTURE: 'AMD64' }).arch, 'x64');
  assert.equal(target('win32', 'ia32', { PROCESSOR_ARCHITECTURE: 'x86', PROCESSOR_ARCHITEW6432: 'AMD64' }).arch, 'x64');
  assert.throws(() => target('win32', 'ia32', { PROCESSOR_ARCHITECTURE: 'x86' }), /no bundled build for the ia32 processor/);
});

test('an unsupported operating system or processor is refused with the plain JAR as the way out', () => {
  for (const [platform, arch, expected] of [
    ['freebsd', 'x64', /no bundled build for this operating system \(freebsd\)/],
    ['linux', 'ia32', /no bundled build for the ia32 processor/],
    ['linux', 'riscv64', /no bundled build for the riscv64 processor/],
  ]) {
    assert.throws(
      () => target(platform, arch),
      (error) => error instanceof LauncherError && expected.test(error.message) && /plain JAR/.test(error.message),
    );
  }
});

test('musl Linux (Alpine) is refused: the bundled Java runtime needs glibc', () => {
  assert.throws(
    () => target('linux', 'x64', {}, probes({ musl: () => true })),
    (error) => error instanceof LauncherError && /musl libc/.test(error.message),
  );
});

test('this machine is supported', () => {
  const t = detectTarget({ platform: process.platform, arch: process.arch, env: process.env });
  assert.match(t.os, /^(linux|macos|windows)$/);
  assert.match(t.arch, /^(x64|arm64)$/);
});
