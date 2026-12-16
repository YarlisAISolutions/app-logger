#!/usr/bin/env node
/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
'use strict';

// npx @app-logger/app-logger <any applogger arguments>
//
// Installs the App Logger release archive once (see ../README.md) and runs it.
// Every argument goes to App Logger unchanged; the launcher has no options of its own.

const { main } = require('../lib/main');

main(process.argv.slice(2)).then(
  (code) => {
    process.exitCode = code;
  },
  (error) => {
    process.stderr.write(`applogger (npx): ${error && error.stack ? error.stack : error}\n`);
    process.exitCode = 1;
  },
);
