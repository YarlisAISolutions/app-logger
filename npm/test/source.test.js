'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { EventEmitter } = require('node:events');
const { Readable } = require('node:stream');
const { pathToFileURL } = require('node:url');
const { parseBase, locate, fetchTo, httpsDownload, SourceError } = require('../lib/source');
const { LauncherError } = require('../lib/errors');
const { tempDir, removeDir } = require('../test-support/release');

/**
 * A stand-in for https.get: `routes` maps a URL to { status, location, body }.
 * Records every URL that was asked for. Nothing touches the network.
 */
function fakeRequest(routes, asked = []) {
  return (url, _options, onResponse) => {
    asked.push(url.href);
    const req = new EventEmitter();
    req.setTimeout = () => req;
    req.destroy = (error) => req.emit('error', error);
    setImmediate(() => {
      const route = routes[url.href];
      if (!route) {
        const error = new Error('getaddrinfo ENOTFOUND ' + url.hostname);
        error.code = 'ENOTFOUND';
        req.emit('error', error);
        return;
      }
      const res = Readable.from(route.body === undefined ? [] : [Buffer.from(route.body)]);
      res.statusCode = route.status;
      res.headers = route.location ? { location: route.location } : {};
      onResponse(res);
    });
    return req;
  };
}

test('the release source is the GitHub releases page, an https mirror or a local directory', () => {
  assert.deepEqual(parseBase(undefined), {
    kind: 'https',
    url: 'https://github.com/YarlisAISolutions/app-logger/releases',
  });
  assert.deepEqual(parseBase('https://mirror.example/applogger/'), { kind: 'https', url: 'https://mirror.example/applogger' });
  const dir = path.resolve('some dir', 'releases');
  assert.deepEqual(parseBase(dir), { kind: 'dir', dir });
  assert.deepEqual(parseBase(pathToFileURL(dir).href), { kind: 'dir', dir });
  assert.equal(
    locate(parseBase('https://mirror.example/r'), ['download', 'v0.1.0', 'SHA256SUMS']),
    'https://mirror.example/r/download/v0.1.0/SHA256SUMS',
  );
  assert.equal(locate({ kind: 'dir', dir }, ['download', 'v0.1.0', 'SHA256SUMS']), path.join(dir, 'download', 'v0.1.0', 'SHA256SUMS'));
});

test('plain http and other schemes are refused as a release source', () => {
  for (const bad of ['http://mirror.example/r', 'HTTP://mirror.example/r', 'ftp://mirror.example/r']) {
    assert.throws(
      () => parseBase(bad),
      (error) => error instanceof LauncherError && /must be an https URL or a local directory/.test(error.message),
      bad,
    );
  }
});

test('a download follows https redirects and writes the body', async () => {
  const dir = tempDir();
  try {
    const asked = [];
    const request = fakeRequest(
      {
        'https://a.example/file': { status: 302, location: 'https://b.example/moved' },
        'https://b.example/moved': { status: 301, location: '/final' },
        'https://b.example/final': { status: 200, body: 'the content' },
      },
      asked,
    );
    const dest = path.join(dir, 'out');
    await httpsDownload('https://a.example/file', dest, { request });
    assert.equal(fs.readFileSync(dest, 'utf8'), 'the content');
    assert.deepEqual(asked, ['https://a.example/file', 'https://b.example/moved', 'https://b.example/final']);
  } finally {
    removeDir(dir);
  }
});

test('a redirect to http is refused and never requested', async () => {
  const dir = tempDir();
  try {
    const asked = [];
    const request = fakeRequest(
      {
        'https://a.example/file': { status: 302, location: 'http://evil.example/file' },
        'http://evil.example/file': { status: 200, body: 'not this' },
      },
      asked,
    );
    await assert.rejects(
      httpsDownload('https://a.example/file', path.join(dir, 'out'), { request }),
      (error) => error instanceof SourceError && error.code === 'REDIRECT' && /not https/.test(error.detail),
    );
    assert.deepEqual(asked, ['https://a.example/file']);
    assert.equal(fs.existsSync(path.join(dir, 'out')), false);
    await assert.rejects(
      httpsDownload('http://a.example/file', path.join(dir, 'out'), { request }),
      (error) => error.code === 'REDIRECT',
    );
  } finally {
    removeDir(dir);
  }
});

test('an endless redirect stops', async () => {
  const dir = tempDir();
  try {
    const request = fakeRequest({ 'https://a.example/loop': { status: 302, location: 'https://a.example/loop' } });
    await assert.rejects(
      httpsDownload('https://a.example/loop', path.join(dir, 'out'), { request }),
      (error) => error.code === 'REDIRECT' && /too many redirects/.test(error.detail),
    );
  } finally {
    removeDir(dir);
  }
});

test('a missing file, a server error, no network and an oversized body are told apart', async () => {
  const dir = tempDir();
  try {
    const request = fakeRequest({
      'https://a.example/missing': { status: 404 },
      'https://a.example/broken': { status: 503 },
      'https://a.example/big': { status: 200, body: 'x'.repeat(100) },
    });
    const dest = path.join(dir, 'out');
    await assert.rejects(httpsDownload('https://a.example/missing', dest, { request }), (e) => e.code === 'NOT_FOUND' && e.detail === 'HTTP 404');
    await assert.rejects(httpsDownload('https://a.example/broken', dest, { request }), (e) => e.code === 'HTTP' && e.detail === 'HTTP 503');
    await assert.rejects(httpsDownload('https://offline.example/x', dest, { request }), (e) => e.code === 'NETWORK' && /ENOTFOUND/.test(e.detail));
    await assert.rejects(httpsDownload('https://a.example/big', dest, { request, maxBytes: 10 }), (e) => e.code === 'TOO_LARGE');
  } finally {
    removeDir(dir);
  }
});

test('a local directory is read like the releases page', async () => {
  const dir = tempDir();
  try {
    const base = parseBase(path.join(dir, 'releases'));
    fs.mkdirSync(path.join(dir, 'releases', 'download', 'v0.1.0'), { recursive: true });
    fs.writeFileSync(path.join(dir, 'releases', 'download', 'v0.1.0', 'SHA256SUMS'), 'sums\n');
    const dest = path.join(dir, 'copy');
    await fetchTo(base, ['download', 'v0.1.0', 'SHA256SUMS'], dest);
    assert.equal(fs.readFileSync(dest, 'utf8'), 'sums\n');
    await assert.rejects(fetchTo(base, ['download', 'v9.9.9', 'SHA256SUMS'], dest), (e) => e instanceof SourceError && e.code === 'NOT_FOUND');
    await assert.rejects(fetchTo(base, ['download', 'v0.1.0'], dest), (e) => e.code === 'NOT_FOUND');
  } finally {
    removeDir(dir);
  }
});
