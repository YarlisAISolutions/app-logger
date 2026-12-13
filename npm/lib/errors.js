/*
 * Copyright 2026 Sireesh Yarlagadda (Yarlis AI Solutions)
 * Licensed under the Apache License, Version 2.0. See the LICENSE file.
 */
'use strict';

const REPO = 'YarlisAISolutions/app-logger';
const RELEASES_URL = `https://github.com/${REPO}/releases`;
const INSTALL_DOCS_URL = `https://github.com/${REPO}#quick-start`;

/** A problem the user can act on: printed as a message, without a stack trace. */
class LauncherError extends Error {
  constructor(message) {
    super(message);
    this.name = 'LauncherError';
  }
}

module.exports = { REPO, RELEASES_URL, INSTALL_DOCS_URL, LauncherError };
