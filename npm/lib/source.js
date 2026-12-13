/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
'use strict';

const fs = require('node:fs');
const path = require('node:path');
const { fileURLToPath } = require('node:url');
const { LauncherError, RELEASES_URL } = require('./errors');

const MAX_REDIRECTS = 8;
const TIMEOUT_MS = 30_000;

/** What fetchTo throws: `code` is NOT_FOUND, NETWORK, HTTP, REDIRECT or TOO_LARGE. */
class SourceError extends Error {
  constructor(code, location, detail) {
    super(`${location}: ${detail}`);
    this.name = 'SourceError';
    this.code = code;
    this.location = location;
    this.detail = detail;
  }
}

/**
 * The place releases come from: the GitHub releases page, an https mirror, or a local
 * directory laid out the same way (download/v<version>/<file>). Plain http is refused.
 */
function parseBase(value) {
  const text = String(value || RELEASES_URL).trim();
  if (/^https:\/\//i.test(text)) {
    return { kind: 'https', url: text.replace(/\/+$/, '') };
  }
  if (/^file:\/\//i.test(text)) {
    return { kind: 'dir', dir: fileURLToPath(text) };
  }
  if (/^[a-z][a-z0-9+.-]*:\/\//i.test(text)) {
    throw new LauncherError(
      `APPLOGGER_BASE_URL must be an https URL or a local directory, not ${text}\n` +
        '  Downloads over plain http are refused: they are not protected in transit.',
    );
  }
  return { kind: 'dir', dir: path.resolve(text) };
}

function locate(base, parts) {
  return base.kind === 'https' ? `${base.url}/${parts.join('/')}` : path.join(base.dir, ...parts);
}

/** Copies or downloads base/parts... to the file `dest`. Rejects with a SourceError. */
async function fetchTo(base, parts, dest, options = {}) {
  const location = locate(base, parts);
  if (base.kind === 'https') {
    await httpsDownload(location, dest, options);
    return location;
  }
  try {
    const stat = fs.statSync(location);
    if (!stat.isFile()) {
      throw new SourceError('NOT_FOUND', location, 'not a file');
    }
    if (options.maxBytes && stat.size > options.maxBytes) {
      throw new SourceError('TOO_LARGE', location, `larger than ${options.maxBytes} bytes`);
    }
    fs.copyFileSync(location, dest);
  } catch (error) {
    if (error instanceof SourceError) {
      throw error;
    }
    if (error.code === 'ENOENT' || error.code === 'ENOTDIR') {
      throw new SourceError('NOT_FOUND', location, 'no such file');
    }
    throw new SourceError('NETWORK', location, error.message);
  }
  return location;
}

/**
 * Downloads an https URL to a file. Redirects are followed only to https URLs.
 * `options.request` replaces https.get in tests.
 */
function httpsDownload(url, dest, options = {}, hops = 0) {
  // Loaded only when something is downloaded: a run that reuses the install needs no TLS.
  const request = options.request || require('node:https').get;
  return new Promise((resolve, reject) => {
    let target;
    try {
      target = new URL(url);
    } catch {
      reject(new SourceError('HTTP', url, 'not a valid URL'));
      return;
    }
    if (target.protocol !== 'https:') {
      reject(new SourceError('REDIRECT', url, 'refusing a URL that is not https'));
      return;
    }
    // Set once a body is being written: failures then wait for the file to close.
    let failBody = null;
    const req = request(target, { headers: { 'User-Agent': 'applogger-npx', Accept: '*/*' } }, (res) => {
      const status = res.statusCode;
      if ([301, 302, 303, 307, 308].includes(status) && res.headers.location) {
        res.resume();
        let next;
        try {
          next = new URL(res.headers.location, target);
        } catch {
          reject(new SourceError('REDIRECT', url, 'redirected to an invalid address'));
          return;
        }
        if (next.protocol !== 'https:') {
          reject(new SourceError('REDIRECT', url, `refusing a redirect to ${next.protocol}//${next.host}, which is not https`));
          return;
        }
        if (hops >= MAX_REDIRECTS) {
          reject(new SourceError('REDIRECT', url, 'too many redirects'));
          return;
        }
        httpsDownload(next.href, dest, options, hops + 1).then(resolve, reject);
        return;
      }
      if (status === 404 || status === 410) {
        res.resume();
        reject(new SourceError('NOT_FOUND', url, `HTTP ${status}`));
        return;
      }
      if (status !== 200) {
        res.resume();
        reject(new SourceError('HTTP', url, `HTTP ${status}`));
        return;
      }
      const out = fs.createWriteStream(dest);
      let received = 0;
      let failed = false;
      const fail = (error) => {
        if (failed) {
          return;
        }
        failed = true;
        res.destroy();
        // Report the failure only once the partial file is closed: on Windows an
        // open handle keeps the caller from removing its temporary directory.
        if (out.closed) {
          reject(error);
          return;
        }
        out.once('close', () => reject(error));
        out.destroy();
      };
      failBody = fail;
      res.on('data', (chunk) => {
        received += chunk.length;
        if (options.maxBytes && received > options.maxBytes) {
          fail(new SourceError('TOO_LARGE', url, `larger than ${options.maxBytes} bytes`));
        }
      });
      res.on('error', (error) => fail(new SourceError('NETWORK', url, error.message)));
      res.on('aborted', () => fail(new SourceError('NETWORK', url, 'the connection was closed early')));
      out.on('error', (error) => fail(new SourceError('NETWORK', url, error.message)));
      out.on('finish', () => {
        if (!failed) {
          resolve();
        }
      });
      res.pipe(out);
    });
    req.setTimeout(TIMEOUT_MS, () => req.destroy(new Error(`no answer within ${TIMEOUT_MS / 1000} seconds`)));
    req.on('error', (error) => {
      const code = error.code && !String(error.message).includes(error.code) ? `${error.code}: ` : '';
      const failure = new SourceError('NETWORK', url, `${code}${error.message}`);
      if (failBody) {
        failBody(failure); // a stall or reset mid-body
      } else {
        reject(failure);
      }
    });
  });
}

module.exports = { SourceError, parseBase, locate, fetchTo, httpsDownload };
