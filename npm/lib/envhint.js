/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
'use strict';

// After a first install, the launcher prints the environment set-up for this OS and
// shell, filled in with the real install directory, ready to copy and paste. It only
// prints: it never edits a shell start-up file, the registry or the PATH itself.

const crypto = require('node:crypto');
const path = require('node:path');

/** A value quoted for sh, bash, zsh and fish: single quotes, ' written as '\''. */
function shQuote(value) {
  return `'${String(value).replace(/'/g, "'\\''")}'`;
}

/** A value quoted for PowerShell: single quotes, ' doubled. */
function psQuote(value) {
  return `'${String(value).replace(/'/g, "''")}'`;
}

/** A fresh random token for APPLOGGER_TOKEN: 32 URL-safe characters, no quoting needed. */
function newToken() {
  return crypto.randomBytes(24).toString('base64url');
}

/** The user config file App Logger looks for (README, "Lookup order", row 4). */
function userConfigFile({ platform, env, homedir }) {
  const home = env.HOME || homedir;
  if (platform === 'win32') {
    return path.win32.join(env.APPDATA || path.win32.join(env.USERPROFILE || homedir, 'AppData', 'Roaming'), 'AppLogger', 'applogger.conf');
  }
  if (platform === 'darwin') {
    return path.posix.join(home, 'Library', 'Application Support', 'AppLogger', 'applogger.conf');
  }
  return path.posix.join(env.XDG_CONFIG_HOME || path.posix.join(home, '.config'), 'applogger', 'applogger.conf');
}

/**
 * The suggested values: { bin, config, token, javaOpts }, for an install in `dir`.
 * `token` is generated fresh unless one is passed (tests).
 */
function suggestedValues({ dir, platform, env = {}, homedir = '', token }) {
  const p = platform === 'win32' ? path.win32 : path.posix;
  return {
    bin: p.join(dir, 'bin'),
    config: userConfigFile({ platform, env, homedir }),
    token: token || newToken(),
    javaOpts: '-Xmx512m',
  };
}

function shellName(env) {
  const shell = (env.SHELL || '').split(/[\\/]/).pop();
  return shell || 'sh';
}

function posixBlock(v, env) {
  const shell = shellName(env);
  if (shell === 'fish') {
    return [
      '  fish: paste into ~/.config/fish/config.fish (or run once in this shell):',
      `    fish_add_path ${shQuote(v.bin)}`,
      `    # set -gx APPLOGGER_CONFIG ${shQuote(v.config)}`,
      `    set -gx APPLOGGER_TOKEN ${shQuote(v.token)}`,
      `    set -gx APPLOGGER_JAVA_OPTS ${shQuote(v.javaOpts)}`,
    ];
  }
  const profile = shell === 'zsh' ? '~/.zshrc' : shell === 'bash' ? '~/.bashrc (macOS: ~/.bash_profile)' : '~/.profile';
  return [
    `  ${shell}: paste into ${profile}, then open a new terminal:`,
    `    export PATH=${shQuote(v.bin)}":$PATH"`,
    `    # export APPLOGGER_CONFIG=${shQuote(v.config)}`,
    `    export APPLOGGER_TOKEN=${shQuote(v.token)}`,
    `    export APPLOGGER_JAVA_OPTS=${shQuote(v.javaOpts)}`,
  ];
}

function windowsBlock(v) {
  const user = (name, value) => `    [Environment]::SetEnvironmentVariable('${name}', ${value}, 'User')`;
  return [
    '  PowerShell: run once; it sets them for your user, then open a new terminal:',
    user('Path', `[Environment]::GetEnvironmentVariable('Path', 'User') + ';' + ${psQuote(v.bin)}`),
    user('APPLOGGER_CONFIG', psQuote(v.config)).replace('    ', '    # '),
    user('APPLOGGER_TOKEN', psQuote(v.token)),
    user('APPLOGGER_JAVA_OPTS', psQuote(v.javaOpts)),
    '  Command Prompt: for this window only:',
    `    set "PATH=${v.bin};%PATH%"`,
    `    rem set "APPLOGGER_CONFIG=${v.config}"`,
    `    set "APPLOGGER_TOKEN=${v.token}"`,
    `    set "APPLOGGER_JAVA_OPTS=${v.javaOpts}"`,
  ];
}

/** The hint as lines of text, without the launcher's prefix. */
function envHint({ dir, platform, env = {}, homedir = '', token }) {
  const v = suggestedValues({ dir, platform, env, homedir, token });
  return [
    'optional: to run `applogger` without npx and configure it, copy the lines for your shell.',
    'The values are suggestions. APPLOGGER_TOKEN is a fresh random token, needed only when App Logger',
    'listens beyond this machine; keep it secret. APPLOGGER_JAVA_OPTS raises the Java heap.',
    'APPLOGGER_CONFIG is commented out: a file it names must exist, and App Logger already finds',
    'that file by itself; uncomment it to point at a config kept somewhere else.',
    ...(platform === 'win32' ? windowsBlock(v) : posixBlock(v, env)),
  ];
}

module.exports = { envHint, suggestedValues, userConfigFile, shQuote, psQuote };
