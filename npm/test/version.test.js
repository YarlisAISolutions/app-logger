'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const pkg = require('../package.json');

const root = path.resolve(__dirname, '..', '..');

test('package.json carries the version in the repository VERSION file', () => {
  const version = fs.readFileSync(path.join(root, 'VERSION'), 'utf8').trim();
  assert.equal(pkg.version, version);
});

test('the package has no dependencies, one command and no install scripts', () => {
  assert.equal(pkg.name, '@app-logger/app-logger');
  assert.deepEqual(pkg.bin, { applogger: 'bin/applogger.js' });
  for (const field of ['dependencies', 'devDependencies', 'optionalDependencies', 'peerDependencies', 'bundledDependencies']) {
    assert.equal(pkg[field], undefined, field);
  }
  for (const script of ['preinstall', 'install', 'postinstall']) {
    assert.equal(pkg.scripts[script], undefined, script);
  }
  assert.equal(pkg.engines.node, '>=18');
  assert.ok(fs.existsSync(path.join(__dirname, '..', pkg.bin.applogger)));
});

test('the package ships the launcher only: no JAR, no Java runtime', () => {
  assert.deepEqual(pkg.files, ['bin/', 'lib/', 'README.md', 'LICENSE', 'NOTICE']);
  const shipped = [];
  for (const dir of ['bin', 'lib']) {
    for (const name of fs.readdirSync(path.join(__dirname, '..', dir))) {
      shipped.push(`${dir}/${name}`);
    }
  }
  assert.ok(shipped.length > 0);
  for (const name of shipped) {
    assert.match(name, /\.js$/, name);
  }
});

test('the bin file starts with a node shebang', () => {
  const text = fs.readFileSync(path.join(__dirname, '..', pkg.bin.applogger), 'utf8');
  assert.ok(text.startsWith('#!/usr/bin/env node\n'));
});
