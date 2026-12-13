'use strict';

// End to end: the real launcher (bin/applogger.js) installs a stand-in release from a
// local release directory into a temporary install directory and runs it. No network.
// Every path contains a space.

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { spawn } = require('node:child_process');
const { BIN, WINDOWS, addRelease, sandbox } = require('../test-support/release');
const { MARKER } = require('../lib/install');
const packageVersion = require('../package.json').version;

const LAUNCHER = WINDOWS ? 'applogger.bat' : 'applogger';

// Kept to what is known to survive a batch file; see run.test.js for the full reasoning.
const ARGS = [
  'run',
  '--file',
  'C:\\logs dir\\app.log',
  'two words',
  '',
  'quote"inside',
  'back\\"slash-quote',
  'ends with backslash\\',
  'amp&ersand',
  'pipe|x',
  '<in>out',
  '100%',
  '%PATH%',
  'caret^here',
  '(paren)',
  'semi;colon,comma=equals',
  'star*question?',
  "single'quote",
  '--flag=value with space',
];

function parsed(result) {
  assert.equal(result.status, 0, `exit ${result.status}\nstdout: ${result.stdout}\nstderr: ${result.stderr}`);
  return JSON.parse(result.stdout);
}

function withSandbox(body) {
  return async () => {
    const box = sandbox();
    try {
      await body(box);
    } finally {
      box.remove();
    }
  };
}

test('first run installs the release, later runs reuse it', withSandbox((box) => {
  addRelease(box.base, packageVersion);

  const first = box.launch(ARGS);
  assert.deepEqual(parsed(first), { version: packageVersion, args: ARGS });
  assert.match(first.stderr, /installing App Logger/);
  assert.match(first.stderr, /checksum verified \(SHA-256\)/);
  assert.ok(first.stderr.includes(box.dir), 'the install directory is named');
  assert.ok(fs.existsSync(path.join(box.dir, 'bin', LAUNCHER)));
  assert.ok(fs.existsSync(path.join(box.dir, 'lib', 'applogger.jar')));
  assert.ok(fs.existsSync(path.join(box.dir, 'conf', 'applogger.conf.example')));
  assert.deepEqual(box.leftovers(), []);

  // The release directory is gone: a second run cannot be downloading anything.
  fs.rmSync(box.base, { recursive: true, force: true });
  const second = box.launch(['tail', 'app']);
  assert.deepEqual(parsed(second), { version: packageVersion, args: ['tail', 'app'] });
  assert.equal(second.stderr, '', 'a run that installs nothing prints nothing of its own');
}));

test('without APPLOGGER_INSTALL_DIR it installs where install.sh and install.ps1 install', withSandbox((box) => {
  addRelease(box.base, packageVersion);
  const result = box.launch(['version'], { APPLOGGER_INSTALL_DIR: '' });
  assert.equal(result.status, 0, result.stderr);
  assert.equal(result.stdout.split(/\r?\n/)[0], `App Logger ${packageVersion}`);
  const expected = WINDOWS
    ? path.join(box.home, 'AppData', 'Local', 'Programs', 'AppLogger')
    : path.join(box.home, '.local', 'share', 'applogger');
  assert.ok(fs.existsSync(path.join(expected, 'lib', 'applogger.jar')), `installed in ${expected}`);
  assert.equal(fs.existsSync(box.dir), false);
}));

test('the exit code of App Logger is the exit code of the launcher', withSandbox((box) => {
  addRelease(box.base, packageVersion);
  for (const code of [0, 3, 4, 77]) {
    assert.equal(box.launch(['exit', String(code)]).status, code);
  }
}));

test('standard input and output pass through', withSandbox((box) => {
  addRelease(box.base, packageVersion);
  box.launch(['version']);
  const result = box.launch(['stdin'], {}, { input: 'line one\nline two\n' });
  assert.equal(result.status, 0, result.stderr);
  assert.equal(result.stdout, 'line one\nline two\n');
}));

test('a checksum mismatch installs nothing and leaves nothing behind', withSandbox((box) => {
  addRelease(box.base, packageVersion, { corrupt: true });
  const result = box.launch(['version']);
  assert.equal(result.status, 1);
  assert.equal(result.stdout, '');
  assert.match(result.stderr, /checksum mismatch for applogger-/);
  assert.match(result.stderr, /expected [0-9a-f]{64}\n\s+actual\s+[0-9a-f]{64}/);
  assert.match(result.stderr, /Nothing was installed/);
  assert.equal(fs.existsSync(box.dir), false);
  assert.deepEqual(box.leftovers(), []);
}));

test('a release that does not exist is reported plainly, with the releases page', withSandbox((box) => {
  const result = box.launch(['version']);
  assert.equal(result.status, 1);
  assert.equal(result.stdout, '');
  assert.ok(result.stderr.includes(`there is no App Logger ${packageVersion} release to download`), result.stderr);
  assert.ok(result.stderr.includes('https://github.com/YarlisAISolutions/app-logger/releases'));
  assert.match(result.stderr, /Nothing was installed/);
  assert.equal(fs.existsSync(box.dir), false);
  assert.deepEqual(box.leftovers(), []);
}));

test('a release without a build for this machine is reported', withSandbox((box) => {
  addRelease(box.base, packageVersion, { omitAsset: true });
  const result = box.launch(['version']);
  assert.equal(result.status, 1);
  assert.match(result.stderr, /has no build for (linux|macos|windows)-(x64|arm64)/);
  assert.equal(fs.existsSync(box.dir), false);
}));

test('a build that does not run here never replaces anything', withSandbox((box) => {
  addRelease(box.base, packageVersion, { brokenApp: true });
  const result = box.launch(['version']);
  assert.equal(result.status, 1);
  assert.match(result.stderr, /does not run on this machine/);
  assert.match(result.stderr, /stand-in: cannot run here/);
  assert.equal(fs.existsSync(box.dir), false);
  assert.deepEqual(box.leftovers(), []);
}));

test('APPLOGGER_VERSION installs that release and upgrades in place, keeping conf/applogger.conf', withSandbox((box) => {
  addRelease(box.base, '0.0.9');
  addRelease(box.base, '0.0.10');

  assert.equal(parsed(box.launch(['x'], { APPLOGGER_VERSION: 'v0.0.9' })).version, '0.0.9');
  const conf = path.join(box.dir, 'conf', 'applogger.conf');
  fs.writeFileSync(conf, '[server]\nport = 9999\n');

  const upgraded = box.launch(['x'], { APPLOGGER_VERSION: '0.0.10' });
  assert.equal(parsed(upgraded).version, '0.0.10');
  assert.match(upgraded.stderr, /replacing App Logger 0\.0\.9 in .* with 0\.0\.10/);
  assert.match(upgraded.stderr, /service restart/);
  assert.equal(fs.readFileSync(conf, 'utf8'), '[server]\nport = 9999\n');
  assert.deepEqual(box.leftovers(), []);

  // a failed upgrade keeps the version that works
  const failed = box.launch(['x'], { APPLOGGER_VERSION: '0.0.11' });
  assert.equal(failed.status, 1);
  assert.match(failed.stderr, /there is no App Logger 0\.0\.11 release/);
  assert.equal(parsed(box.launch(['x'], { APPLOGGER_VERSION: '0.0.10' })).version, '0.0.10');
  assert.equal(fs.readFileSync(conf, 'utf8'), '[server]\nport = 9999\n');
}));

test('an upgrade that fails runs the installed version, so it can still be stopped', withSandbox((box) => {
  addRelease(box.base, '0.0.1');
  assert.equal(parsed(box.launch(['x'], { APPLOGGER_VERSION: '0.0.1' })).version, '0.0.1');
  // this package's own version is not released: the upgrade cannot happen
  const result = box.launch(['x']);
  assert.equal(result.status, 0);
  assert.equal(parsed(result).version, '0.0.1');
  assert.match(result.stderr, /could not upgrade to .*; using the installed 0\.0\.1/);
  assert.deepEqual(box.leftovers(), []);
}));

test('a newer install is kept: this package never downgrades one', withSandbox((box) => {
  addRelease(box.base, '99.0.0');
  assert.equal(parsed(box.launch(['x'], { APPLOGGER_VERSION: '99.0.0' })).version, '99.0.0');
  fs.rmSync(box.base, { recursive: true, force: true });
  const result = box.launch(['x']);
  assert.equal(parsed(result).version, '99.0.0');
  assert.equal(result.stderr, '');
}));

test('an install made by install.sh or install.ps1 (no marker file) is recognised and reused', withSandbox((box) => {
  addRelease(box.base, packageVersion);
  box.launch(['version']);
  const marker = path.join(box.dir, MARKER);
  assert.equal(JSON.parse(fs.readFileSync(marker, 'utf8')).version, packageVersion);

  fs.rmSync(marker);
  fs.rmSync(box.base, { recursive: true, force: true });
  const result = box.launch(['x']);
  assert.equal(parsed(result).version, packageVersion);
  assert.equal(result.stderr, '');
  assert.equal(JSON.parse(fs.readFileSync(marker, 'utf8')).version, packageVersion, 'the answer is remembered');
}));

test('a directory that is not an App Logger installation is left alone', withSandbox((box) => {
  addRelease(box.base, packageVersion);
  fs.mkdirSync(box.dir, { recursive: true });
  fs.writeFileSync(path.join(box.dir, 'notes.txt'), 'mine');
  const result = box.launch(['version']);
  assert.equal(result.status, 1);
  assert.match(result.stderr, /exists and is not an App Logger installation/);
  assert.deepEqual(fs.readdirSync(box.dir), ['notes.txt']);

  const home = box.launch(['version'], { APPLOGGER_INSTALL_DIR: box.home });
  assert.equal(home.status, 1);
  assert.match(home.stderr, /refusing to install into/);
}));

test('an empty install directory is used', withSandbox((box) => {
  addRelease(box.base, packageVersion);
  fs.mkdirSync(box.dir, { recursive: true });
  assert.equal(parsed(box.launch(['x'])).version, packageVersion);
}));

test('bad settings are refused before anything is fetched', withSandbox((box) => {
  const version = box.launch(['version'], { APPLOGGER_VERSION: '1.0; rm -rf /' });
  assert.equal(version.status, 1);
  assert.match(version.stderr, /is not a version like 0\.1\.0/);

  const http = box.launch(['version'], { APPLOGGER_BASE_URL: 'http://mirror.example/releases' });
  assert.equal(http.status, 1);
  assert.match(http.stderr, /must be an https URL or a local directory/);
  assert.equal(fs.existsSync(box.dir), false);
}));

test('a file:// release directory works like a plain path', withSandbox((box) => {
  addRelease(box.base, packageVersion);
  const url = require('node:url').pathToFileURL(box.base).href;
  assert.equal(parsed(box.launch(['x'], { APPLOGGER_BASE_URL: url })).version, packageVersion);
}));

test('SIGTERM and SIGINT are passed on to App Logger', { skip: WINDOWS && 'Windows has no signals to pass on' }, withSandbox(async (box) => {
  addRelease(box.base, packageVersion);
  box.launch(['version']);
  for (const [signal, code] of [['SIGTERM', 42], ['SIGINT', 41]]) {
    const child = spawn(process.execPath, [BIN, 'wait'], { env: box.env, stdio: ['ignore', 'pipe', 'inherit'] });
    let out = '';
    const done = new Promise((resolve) => child.on('exit', (status, killedBy) => resolve({ status, killedBy })));
    await new Promise((resolve) => {
      child.stdout.on('data', (chunk) => {
        out += chunk;
        if (out.includes('ready')) {
          resolve();
        }
      });
    });
    child.kill(signal);
    const result = await done;
    assert.deepEqual(result, { status: code, killedBy: null }, signal);
    assert.match(out, new RegExp(`got ${signal}`));
  }
}));

test('process-group SIGINT and SIGHUP reach App Logger once, not twice', { skip: WINDOWS && 'Windows has no signals to pass on' }, withSandbox(async (box) => {
  addRelease(box.base, packageVersion);
  box.launch(['version']);
  for (const [signal, code] of [['SIGINT', 41], ['SIGHUP', 43]]) {
    const child = spawn(process.execPath, [BIN, 'wait', '100'], {
      env: box.env,
      detached: true,
      stdio: ['ignore', 'pipe', 'inherit'],
    });
    let out = '';
    const done = new Promise((resolve) => child.on('exit', (status, killedBy) => resolve({ status, killedBy })));
    await new Promise((resolve) => {
      child.stdout.on('data', (chunk) => {
        out += chunk;
        if (out.includes('ready')) {
          resolve();
        }
      });
    });
    process.kill(-child.pid, signal);
    const result = await done;
    assert.deepEqual(result, { status: code, killedBy: null }, signal);
    assert.equal((out.match(new RegExp(`got ${signal}`, 'g')) || []).length, 1, `${signal} output:\n${out}`);
  }
}));

test('when App Logger is ended by a signal, the launcher ends the same way', { skip: WINDOWS && 'Windows has no signals' }, withSandbox((box) => {
  addRelease(box.base, packageVersion);
  const result = box.launch(['die', 'SIGKILL']);
  assert.equal(result.signal, 'SIGKILL');
}));
