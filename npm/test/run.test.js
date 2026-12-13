'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const path = require('node:path');
const { quoteWindowsArgument, escapeBatchArgument, escapeBatchCommand, launchSpec } = require('../lib/run');
const { LauncherError } = require('../lib/errors');

// Arguments that are easy to get wrong on the way through cmd.exe and a batch file.
const AWKWARD = [
  'plain',
  'two words',
  '',
  'C:\\logs dir\\app.log',
  'C:\\ends with backslash\\',
  'quote"inside',
  'back\\"slash-quote',
  'amp&ersand',
  'pipe|x',
  'a&&b||c',
  '<in>out',
  '100%',
  '%PATH%',
  'caret^here',
  '(paren)',
  '!bang!',
  'semi;colon,comma=equals',
  'star*question?',
  "single'quote`tick",
  '--flag=value with space',
  ' leading and trailing ',
];

/** What cmd.exe does to a line in one pass, as far as carets go: '^x' becomes 'x'. */
function stripCarets(text) {
  return text.replace(/\^(.)/gs, '$1');
}

/** Splits a command line the way the Windows C runtime does (CommandLineToArgvW rules). */
function splitWindowsCommandLine(line) {
  const args = [];
  let i = 0;
  while (i < line.length) {
    while (line[i] === ' ') {
      i++;
    }
    if (i >= line.length) {
      break;
    }
    let arg = '';
    let quoted = false;
    for (; i < line.length; i++) {
      const ch = line[i];
      if (ch === '\\') {
        let count = 0;
        while (line[i] === '\\') {
          count++;
          i++;
        }
        if (line[i] === '"') {
          arg += '\\'.repeat(Math.floor(count / 2));
          if (count % 2 === 1) {
            arg += '"';
          } else {
            quoted = !quoted;
          }
        } else {
          arg += '\\'.repeat(count);
          i--;
        }
      } else if (ch === '"') {
        quoted = !quoted;
      } else if (ch === ' ' && !quoted) {
        break;
      } else {
        arg += ch;
      }
    }
    args.push(arg);
  }
  return args;
}

test('macOS and Linux start bin/applogger directly with the argument array', () => {
  const dir = path.join(path.sep, 'opt', 'app logger');
  for (const platform of ['linux', 'darwin']) {
    const spec = launchSpec(dir, AWKWARD, { platform, env: {} });
    assert.equal(spec.command, path.join(dir, 'bin', 'applogger'));
    assert.deepEqual(spec.args, AWKWARD);
    assert.equal(spec.options.shell, undefined);
  }
});

test('a Windows argument is quoted for the C runtime', () => {
  assert.equal(quoteWindowsArgument('plain'), '"plain"');
  assert.equal(quoteWindowsArgument(''), '""');
  assert.equal(quoteWindowsArgument('two words'), '"two words"');
  assert.equal(quoteWindowsArgument('say "hi"'), '"say \\"hi\\""');
  assert.equal(quoteWindowsArgument('C:\\dir\\'), '"C:\\dir\\\\"');
  assert.equal(quoteWindowsArgument('a\\"b'), '"a\\\\\\"b"');
  assert.equal(quoteWindowsArgument('a\\b'), '"a\\b"');
});

test('a batch-file argument has every cmd.exe metacharacter escaped twice', () => {
  assert.equal(escapeBatchArgument('plain'), '^^^"plain^^^"');
  assert.equal(escapeBatchArgument('a b'), '^^^"a^^^ b^^^"');
  assert.equal(escapeBatchArgument('a&b'), '^^^"a^^^&b^^^"');
  assert.equal(escapeBatchArgument('%PATH%'), '^^^"^^^%PATH^^^%^^^"');
  assert.equal(escapeBatchArgument(''), '^^^"^^^"');
  assert.equal(escapeBatchCommand('C:\\Program Files (x86)\\App\\bin\\applogger.bat'), 'C:\\Program^ Files^ ^(x86^)\\App\\bin\\applogger.bat');
});

test('no bare metacharacter is left for cmd.exe in either pass', () => {
  for (const arg of AWKWARD) {
    for (const text of [escapeBatchArgument(arg), stripCarets(escapeBatchArgument(arg))]) {
      const bare = text.replace(/\^./gs, '');
      assert.doesNotMatch(bare, /[()\][%!^"`<>&|;, *?]/, `${JSON.stringify(arg)} leaves ${JSON.stringify(bare)}`);
    }
  }
});

test('arguments come back unchanged after two cmd.exe passes and the C runtime split', () => {
  const spec = launchSpec('C:\\Users\\A User\\AppData\\Local\\Programs\\AppLogger', AWKWARD, {
    platform: 'win32',
    env: { ComSpec: 'C:\\Windows\\System32\\cmd.exe' },
  });
  assert.equal(spec.command, 'C:\\Windows\\System32\\cmd.exe');
  assert.deepEqual(spec.args.slice(0, 3), ['/d', '/s', '/c']);
  assert.equal(spec.args.length, 4);
  assert.equal(spec.options.windowsVerbatimArguments, true);
  assert.equal(spec.options.shell, undefined);

  // /s removes the outer quotes; the first pass runs the batch file, the second is %*.
  const line = spec.args[3];
  assert.ok(line.startsWith('"') && line.endsWith('"'));
  const firstPass = stripCarets(line.slice(1, -1));
  const bat = 'C:\\Users\\A User\\AppData\\Local\\Programs\\AppLogger\\bin\\applogger.bat';
  assert.ok(firstPass.startsWith(`${bat} `), firstPass.slice(0, 120));
  const secondPass = stripCarets(firstPass.slice(bat.length + 1));
  assert.deepEqual(splitWindowsCommandLine(secondPass), AWKWARD);
});

test('Windows falls back to System32\\cmd.exe when ComSpec is not set', () => {
  const spec = launchSpec('C:\\AppLogger', ['version'], { platform: 'win32', env: { SystemRoot: 'D:\\Win' } });
  assert.equal(spec.command, 'D:\\Win\\System32\\cmd.exe');
});

test('a line break in an argument is refused on Windows, where a batch file cannot receive it', () => {
  assert.throws(
    () => launchSpec('C:\\AppLogger', ['one\ntwo'], { platform: 'win32', env: {} }),
    (error) => error instanceof LauncherError && /line break/.test(error.message),
  );
  assert.deepEqual(launchSpec('/opt/applogger', ['one\ntwo'], { platform: 'linux', env: {} }).args, ['one\ntwo']);
});
