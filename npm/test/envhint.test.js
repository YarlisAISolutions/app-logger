'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const { spawnSync } = require('node:child_process');
const { envHint, userConfigFile, shQuote, psQuote } = require('../lib/envhint');

const TOKEN = 'tok_en-123';
const text = (options) => envHint({ token: TOKEN, ...options }).join('\n');

test('zsh gets export lines for ~/.zshrc with the real bin directory', () => {
  const out = text({ dir: '/home/a b/.local/share/applogger', platform: 'linux', env: { SHELL: '/bin/zsh', HOME: '/home/a b' } });
  assert.match(out, /zsh: paste into ~\/\.zshrc/);
  assert.ok(out.includes(`export PATH='/home/a b/.local/share/applogger/bin'":$PATH"`));
  assert.ok(out.includes(`export APPLOGGER_TOKEN='${TOKEN}'`));
  assert.ok(out.includes("export APPLOGGER_JAVA_OPTS='-Xmx512m'"));
  assert.ok(out.includes("# export APPLOGGER_CONFIG='/home/a b/.config/applogger/applogger.conf'"), 'config stays commented out');
});

test('fish gets fish syntax, an unknown shell gets ~/.profile', () => {
  assert.match(text({ dir: '/x', platform: 'linux', env: { SHELL: '/usr/bin/fish' } }), /fish_add_path '\/x\/bin'/);
  assert.match(text({ dir: '/x', platform: 'linux', env: {} }), /sh: paste into ~\/\.profile/);
});

test('Windows gets PowerShell (user scope) and Command Prompt lines with backslashes', () => {
  const dir = 'C:\\Users\\o\'neil\\AppData\\Local\\Programs\\AppLogger';
  const out = text({ dir, platform: 'win32', env: { APPDATA: 'C:\\Users\\o\'neil\\AppData\\Roaming' } });
  assert.ok(out.includes(`[Environment]::GetEnvironmentVariable('Path', 'User') + ';' + 'C:\\Users\\o''neil\\AppData\\Local\\Programs\\AppLogger\\bin'`));
  assert.ok(out.includes(`[Environment]::SetEnvironmentVariable('APPLOGGER_TOKEN', '${TOKEN}', 'User')`));
  assert.ok(out.includes(`# [Environment]::SetEnvironmentVariable('APPLOGGER_CONFIG', 'C:\\Users\\o''neil\\AppData\\Roaming\\AppLogger\\applogger.conf', 'User')`));
  assert.ok(out.includes(`set "PATH=${dir}\\bin;%PATH%"`));
  assert.ok(out.includes('rem set "APPLOGGER_CONFIG='));
  assert.doesNotMatch(out, /setx/, 'setx truncates PATH; never suggested');
});

test('the user config file follows the documented lookup order', () => {
  assert.equal(userConfigFile({ platform: 'darwin', env: { HOME: '/Users/a' } }), '/Users/a/Library/Application Support/AppLogger/applogger.conf');
  assert.equal(userConfigFile({ platform: 'linux', env: { HOME: '/h', XDG_CONFIG_HOME: '/xdg' } }), '/xdg/applogger/applogger.conf');
});

test('a fresh token is generated on each call when none is given', () => {
  const a = envHint({ dir: '/x', platform: 'linux', env: {} }).join('\n').match(/APPLOGGER_TOKEN='([^']+)'/)[1];
  const b = envHint({ dir: '/x', platform: 'linux', env: {} }).join('\n').match(/APPLOGGER_TOKEN='([^']+)'/)[1];
  assert.match(a, /^[A-Za-z0-9_-]{32}$/);
  assert.notEqual(a, b);
});

test('shQuote round-trips through a real sh', { skip: process.platform === 'win32' }, () => {
  const value = "it's a \"path\" with $HOME and `ticks`";
  const result = spawnSync('sh', ['-c', `printf %s ${shQuote(value)}`], { encoding: 'utf8' });
  assert.equal(result.stdout, value);
});

test('psQuote doubles single quotes', () => {
  assert.equal(psQuote("o'neil"), "'o''neil'");
});
