/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
'use strict';

const os = require('node:os');
const path = require('node:path');
const { spawn } = require('node:child_process');
const { LauncherError } = require('./errors');

// Characters cmd.exe gives a meaning to. Each gets a '^' in front.
const CMD_META = /([()\][%!^"`<>&|;, *?])/g;

/** Quotes one argument the way the Windows C runtime (and so java.exe) reads it back. */
function quoteWindowsArgument(arg) {
  let out = '"';
  let backslashes = 0;
  for (const ch of String(arg)) {
    if (ch === '\\') {
      backslashes++;
      continue;
    }
    if (ch === '"') {
      // backslashes before a quote are doubled, and the quote gets one of its own
      out += '\\'.repeat(backslashes * 2 + 1) + '"';
    } else {
      out += '\\'.repeat(backslashes) + ch;
    }
    backslashes = 0;
  }
  // backslashes before the closing quote are doubled
  return out + '\\'.repeat(backslashes * 2) + '"';
}

/**
 * One argument for a batch file that hands its arguments on with %*.
 *
 * cmd.exe reads the text twice: once on the command line that starts the batch file, and
 * once more inside it, where %* is replaced by the arguments. So the argument is quoted
 * for the program at the end (java.exe), and then every cmd.exe metacharacter, the quotes
 * included, is escaped with '^' twice. With no bare quote left, cmd.exe never sees a
 * quoted region, and nothing in the argument can act as an operator in either pass.
 */
function escapeBatchArgument(arg) {
  return quoteWindowsArgument(arg).replace(CMD_META, '^$1').replace(CMD_META, '^$1');
}

/** The batch file's own path: read once by cmd.exe, so escaped once. */
function escapeBatchCommand(file) {
  return String(file).replace(CMD_META, '^$1');
}

/**
 * How to start the installed App Logger with `args`: { command, args, options } for
 * child_process.spawn. Never uses `shell: true`.
 *
 * macOS and Linux: bin/applogger is started directly with the argument array.
 * Windows: a .bat file can only be run by cmd.exe (Node refuses to start one without a
 * shell since CVE-2024-27980), so cmd.exe is started with a command line built here.
 */
function launchSpec(dir, args, { platform, env }) {
  if (platform !== 'win32') {
    return { command: path.join(dir, 'bin', 'applogger'), args: [...args], options: {} };
  }
  for (const arg of args) {
    if (/[\r\n\0]/.test(arg)) {
      throw new LauncherError(
        'an argument contains a line break, which cannot be passed to applogger.bat on Windows',
      );
    }
  }
  const bat = path.win32.join(dir, 'bin', 'applogger.bat');
  const line = [escapeBatchCommand(bat), ...args.map(escapeBatchArgument)].join(' ');
  const root = env.SystemRoot || env.SYSTEMROOT || env.windir || 'C:\\Windows';
  const cmd = env.ComSpec || env.COMSPEC || path.win32.join(root, 'System32', 'cmd.exe');
  return {
    command: cmd,
    // /d: no AutoRun commands; /s with the outer quotes: the line is taken as written
    args: ['/d', '/s', '/c', `"${line}"`],
    options: { windowsVerbatimArguments: true, windowsHide: false },
  };
}

/**
 * Runs the installed App Logger with the user's arguments and this process's stdin,
 * stdout and stderr. Resolves with its exit code.
 *
 * macOS and Linux: App Logger runs in its own process group so terminal signals (SIGINT,
 * SIGHUP) are not delivered twice; SIGINT, SIGTERM and SIGHUP are passed on once, and
 * when App Logger is ended by a signal this process ends the same way. Windows: Ctrl+C
 * reaches every program in the console by itself, so nothing is passed on; this process
 * only waits.
 */
function run(dir, args, { platform, env }) {
  const spec = launchSpec(dir, args, { platform, env });
  return new Promise((resolve, reject) => {
    const child = spawn(spec.command, spec.args, {
      ...spec.options,
      detached: platform !== 'win32',
      env,
      stdio: 'inherit',
    });
    const signals = platform === 'win32' ? ['SIGINT', 'SIGBREAK'] : ['SIGINT', 'SIGTERM', 'SIGHUP'];
    const handlers = new Map();
    for (const signal of signals) {
      const handler = () => {
        if (platform !== 'win32') {
          try {
            child.kill(signal);
          } catch {
            // it has ended already
          }
        }
      };
      handlers.set(signal, handler);
      process.on(signal, handler);
    }
    const release = () => {
      for (const [signal, handler] of handlers) {
        process.removeListener(signal, handler);
      }
    };
    child.on('error', (error) => {
      release();
      reject(new LauncherError(`could not start ${spec.command}: ${error.message}`));
    });
    child.on('exit', (code, signal) => {
      release();
      if (signal) {
        // End the way App Logger ended, so the caller sees the same signal.
        try {
          process.kill(process.pid, signal);
        } catch {
          // fall through to the exit code
        }
        const number = os.constants.signals[signal] || 0;
        setTimeout(() => resolve(128 + number), 200);
        return;
      }
      resolve(code === null ? 1 : code);
    });
  });
}

module.exports = { quoteWindowsArgument, escapeBatchArgument, escapeBatchCommand, launchSpec, run };
