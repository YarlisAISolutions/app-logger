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

/** A value quoted for sh, bash and zsh: single quotes, ' written as '\''. */
function shQuote(value) {
  return `'${String(value).replace(/'/g, "'\\''")}'`;
}

/** A value quoted for fish, where \ and ' are escaped with \ inside single quotes. */
function fishQuote(value) {
  return `'${String(value).replace(/[\\']/g, '\\$&')}'`;
}

/** A value quoted for PowerShell, which also ends a string at a typographic single quote. */
function psQuote(value) {
  return `'${String(value).replace(/['\u2018\u2019\u201a\u201b]/g, '$&$&')}'`;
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

const EXPORT_SHELLS = ['sh', 'bash', 'zsh', 'dash', 'ash', 'ksh'];

/** The login shell when its syntax is known here; otherwise the platform's usual one. */
function shellName(env, platform) {
  const shell = (env.SHELL || '').split(/[\\/]/).pop();
  if (shell === 'fish' || EXPORT_SHELLS.includes(shell)) {
    return shell;
  }
  return !shell && platform === 'darwin' ? 'zsh' : 'sh';
}

function posixBlock(v, env, platform) {
  const shell = shellName(env, platform);
  if (shell === 'fish') {
    return [
      '  fish: paste into ~/.config/fish/config.fish (or run once in this shell):',
      `    fish_add_path ${fishQuote(v.bin)}`,
      `    # set -gx APPLOGGER_CONFIG ${fishQuote(v.config)}`,
      `    # set -gx APPLOGGER_TOKEN ${fishQuote(v.token)}`,
      `    set -gx APPLOGGER_JAVA_OPTS ${fishQuote(v.javaOpts)}`,
    ];
  }
  const profile = shell === 'zsh' ? '~/.zshrc' : shell === 'bash' ? '~/.bashrc (macOS: ~/.bash_profile)' : '~/.profile';
  return [
    `  ${shell}: paste into ${profile}, then open a new terminal:`,
    `    export PATH=${shQuote(v.bin)}":$PATH"`,
    `    # export APPLOGGER_CONFIG=${shQuote(v.config)}`,
    `    # export APPLOGGER_TOKEN=${shQuote(v.token)}`,
    `    export APPLOGGER_JAVA_OPTS=${shQuote(v.javaOpts)}`,
  ];
}

function windowsBlock(v) {
  const user = (name, value) => `    [Environment]::SetEnvironmentVariable('${name}', ${value}, 'User')`;
  return [
    '  PowerShell: run once; it sets them for your user, then open a new terminal:',
    // The raw registry value, as install.ps1 does: entries such as %USERPROFILE%\bin stay as they are.
    "    $k = [Microsoft.Win32.Registry]::CurrentUser.OpenSubKey('Environment', $true)",
    `    $k.SetValue('Path', [string]$k.GetValue('Path', '', 'DoNotExpandEnvironmentNames') + ';' + ${psQuote(v.bin)}, 'ExpandString')`,
    // Clearing a name that is not set only tells running programs that the environment changed.
    "    [Environment]::SetEnvironmentVariable('APPLOGGER_INSTALL_NOTIFY', $null, 'User')",
    user('APPLOGGER_CONFIG', psQuote(v.config)).replace('    ', '    # '),
    user('APPLOGGER_TOKEN', psQuote(v.token)).replace('    ', '    # '),
    user('APPLOGGER_JAVA_OPTS', psQuote(v.javaOpts)),
    '  Command Prompt: for this window only:',
    `    set "PATH=${v.bin};%PATH%"`,
    `    rem set "APPLOGGER_CONFIG=${v.config}"`,
    `    rem set "APPLOGGER_TOKEN=${v.token}"`,
    `    set "APPLOGGER_JAVA_OPTS=${v.javaOpts}"`,
  ];
}

/** The hint as lines of text, without the launcher's prefix. */
function envHint({ dir, platform, env = {}, homedir = '', token }) {
  const v = suggestedValues({ dir, platform, env, homedir, token });
  return [
    'optional: to run `applogger` without npx and configure it, copy the lines for your shell.',
    'The values are suggestions. APPLOGGER_JAVA_OPTS raises the Java heap. Two lines are commented out:',
    'APPLOGGER_TOKEN, a fresh random token: once set, `applogger run` asks for it on every request, on',
    'this machine too. Needed only when App Logger listens beyond this machine; keep it secret.',
    'APPLOGGER_CONFIG: the file it names must exist, and App Logger already finds that one by itself;',
    'uncomment it to point at a config kept somewhere else.',
    ...(platform === 'win32' ? windowsBlock(v) : posixBlock(v, env, platform)),
  ];
}

module.exports = { envHint, suggestedValues, userConfigFile, shQuote, fishQuote, psQuote };
