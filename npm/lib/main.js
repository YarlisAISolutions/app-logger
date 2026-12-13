/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
'use strict';

const os = require('node:os');
const { LauncherError } = require('./errors');
const { resolveSettings, ensureInstalled, runCleanups } = require('./install');
const { run } = require('./run');
const packageVersion = require('../package.json').version;

const PREFIX = 'applogger (npx): ';

/**
 * Installs App Logger when it is not there yet, then runs it with `argv`.
 * Resolves with the exit code for this process. Everything the launcher itself prints
 * goes to stderr, so App Logger's standard output stays exactly what it wrote.
 */
async function main(argv, overrides = {}) {
  const context = {
    env: process.env,
    platform: process.platform,
    arch: process.arch,
    homedir: os.homedir(),
    log: (text) => process.stderr.write(`${PREFIX}${text}\n`),
    ...overrides,
  };

  // An interrupted install removes what it had unpacked so far.
  const signals = context.platform === 'win32' ? ['SIGINT', 'SIGBREAK'] : ['SIGINT', 'SIGTERM', 'SIGHUP'];
  const interrupted = (signal) => {
    runCleanups();
    process.exit(128 + (os.constants.signals[signal] || 1));
  };
  for (const signal of signals) {
    process.on(signal, interrupted);
  }

  let installed;
  try {
    const settings = resolveSettings({ ...context, packageVersion });
    installed = await ensureInstalled(settings, context);
  } catch (error) {
    if (error instanceof LauncherError) {
      process.stderr.write(`${PREFIX}${error.message}\n`);
      return 1;
    }
    throw error;
  } finally {
    for (const signal of signals) {
      process.removeListener(signal, interrupted);
    }
  }

  try {
    return await run(installed.dir, argv, context);
  } catch (error) {
    if (error instanceof LauncherError) {
      process.stderr.write(`${PREFIX}${error.message}\n`);
      return 1;
    }
    throw error;
  }
}

module.exports = { main };
