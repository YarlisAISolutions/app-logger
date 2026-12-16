/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
'use strict';

// Runs before 'npm pack' and 'npm publish'. Refuses to pack when package.json and the
// repository's VERSION file disagree, and copies LICENSE and NOTICE into the package.

const fs = require('node:fs');
const path = require('node:path');

const packageDir = path.resolve(__dirname, '..');
const root = path.resolve(packageDir, '..');
const version = fs.readFileSync(path.join(root, 'VERSION'), 'utf8').trim();
const packageVersion = require(path.join(packageDir, 'package.json')).version;

if (version !== packageVersion) {
  console.error(`npm/package.json says ${packageVersion} but the VERSION file says ${version}; make them equal.`);
  process.exit(1);
}
for (const name of ['LICENSE', 'NOTICE']) {
  fs.copyFileSync(path.join(root, name), path.join(packageDir, name));
}
console.error(`@app-logger/app-logger ${version}: LICENSE and NOTICE copied.`);
