/* App Logger dashboard — vanilla ES2020, no dependencies.
 * Security: every piece of server data (log lines, labels, paths, messages) is written with
 * textContent / text nodes. innerHTML is never used. */
(function () {
  'use strict';

  // ------------------------------------------------------------------ storage (may throw: private mode, disabled)
  const P = 'applogger.';
  /* The source name from the URL hash. A malformed escape (e.g. "#%") must not break the page. */
  function hashName() {
    try {
      return decodeURIComponent(location.hash.replace(/^#\/?/, ''));
    } catch (e) {
      return '';
    }
  }

  function lsGet(k) { try { return localStorage.getItem(P + k); } catch (e) { return null; } }
  function lsSet(k, v) { try { localStorage.setItem(P + k, v); } catch (e) { /* ignore */ } }
  function ssGet(k) { try { return sessionStorage.getItem(P + k); } catch (e) { return null; } }
  function ssSet(k, v) { try { sessionStorage.setItem(P + k, v); } catch (e) { /* ignore */ } }
  function ssDel(k) { try { sessionStorage.removeItem(P + k); } catch (e) { /* ignore */ } }

  // ------------------------------------------------------------------ theme first (runs in <head>, avoids a flash)
  const root = document.documentElement;
  function systemTheme() {
    try { return matchMedia('(prefers-color-scheme: light)').matches ? 'light' : 'dark'; } catch (e) { return 'dark'; }
  }
  const savedTheme = lsGet('theme');
  root.setAttribute('data-theme', savedTheme === 'light' || savedTheme === 'dark' ? savedTheme : systemTheme());

  document.addEventListener('DOMContentLoaded', init);

  // ------------------------------------------------------------------ state
  const S = {
    token: ssGet('token') || '',
    sources: [],          // summaries
    selected: lsGet('source') || '',
    snap: null,           // current full snapshot (selected source)
    pendingSnap: null,    // arrived while the user was scrolled up
    fileIdx: 0,
    lines: lsGet('lines') || '200',
    refresh: Number(lsGet('refresh') || 5),
    wrap: lsGet('wrap') != null ? lsGet('wrap') === '1' : (window.innerWidth || 1024) < 560,
    follow: true,
    q: '',
    needAuth: false,
    down: false,
    lastOk: 0,            // ms timestamp of last successful API response
    serverSkew: 0,
    timer: 0,
    inflight: false,
    version: '',
    renderKey: '',
  };
  const REFRESH_CHOICES = [0, 2, 5, 15, 60];
  if (!REFRESH_CHOICES.includes(S.refresh)) S.refresh = 5;
  if (!['50', '100', '200', '500', 'all'].includes(S.lines)) S.lines = '200';

  let $ = {};

  // ------------------------------------------------------------------ helpers
  function el(tag, cls, text) {
    const n = document.createElement(tag);
    if (cls) n.className = cls;
    if (text != null) n.textContent = String(text);
    return n;
  }
  function clear(n) { while (n.firstChild) n.removeChild(n.firstChild); }
  function plural(n, one, many) { return n + ' ' + (n === 1 ? one : (many || one + 's')); }
  function fmtNum(n) { return (n == null || isNaN(n)) ? '–' : Number(n).toLocaleString('en-US'); }
  function fmtBytes(b) {
    if (b == null) return '–';
    const u = ['B', 'KB', 'MB', 'GB', 'TB'];
    let i = 0, v = Number(b);
    while (v >= 1024 && i < u.length - 1) { v /= 1024; i++; }
    return (i === 0 ? v : v < 10 ? v.toFixed(1) : Math.round(v)) + ' ' + u[i];
  }
  function fmtDur(ms) {
    if (ms == null) return '–';
    const s = Math.round(ms / 1000);
    if (ms < 1000) return ms + 'ms';
    if (s < 60) return s + 's';
    if (s < 3600) return (s % 60 ? Math.floor(s / 60) + 'm ' + (s % 60) + 's' : (s / 60) + 'm');
    if (s < 86400) return Math.floor(s / 3600) + 'h ' + Math.floor((s % 3600) / 60) + 'm';
    return Math.floor(s / 86400) + 'd ' + Math.floor((s % 86400) / 3600) + 'h';
  }
  function now() { return Date.now() + S.serverSkew; }
  function parseTime(iso) { const t = iso ? Date.parse(iso) : NaN; return isNaN(t) ? null : t; }
  function ago(iso) {
    const t = parseTime(iso);
    if (t == null) return 'never';
    const d = Math.max(0, now() - t);
    if (d < 5000) return 'just now';
    return fmtDur(Math.floor(d / 1000) * 1000) + ' ago';
  }
  function until(iso) {
    const t = parseTime(iso);
    if (t == null) return '–';
    const d = t - now();
    if (d <= 500) return 'due now';
    return 'in ' + fmtDur(Math.ceil(d / 1000) * 1000);
  }
  function localTime(iso) {
    const t = parseTime(iso);
    return t == null ? '' : new Date(t).toLocaleString();
  }
  function srcUrl(name, extra) {
    let u = '/api/v1/sources/' + encodeURIComponent(name) + (extra || '');
    const p = new URLSearchParams();
    const sum = (S.snap && S.snap.name === name) ? S.snap : S.sources.find((s) => s.name === name);
    const cap = sum ? sum.linesRequested : null;
    if (S.lines !== 'all' && !(cap && Number(S.lines) >= cap)) p.set('lines', S.lines);
    if (S.q) p.set('q', S.q);
    const qs = p.toString();
    return qs ? u + '?' + qs : u;
  }
  function withParam(url, k, v) { return url + (url.indexOf('?') >= 0 ? '&' : '?') + k + '=' + v; }

  let toastTimer = 0;
  function toast(msg) {
    $.toast.textContent = msg;
    $.toast.hidden = false;
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => { $.toast.hidden = true; }, 2200);
  }

  // ------------------------------------------------------------------ API
  class ApiError extends Error {
    constructor(status, code, message) { super(message); this.status = status; this.code = code; }
  }
  async function api(path, opts) {
    const headers = { Accept: 'application/json' };
    if (S.token) headers.Authorization = 'Bearer ' + S.token;
    let res;
    try {
      res = await fetch(path, { headers, cache: 'no-store', credentials: 'same-origin', signal: opts && opts.signal });
    } catch (e) {
      if (e && e.name === 'AbortError') throw e;
      throw new ApiError(0, 'unreachable', 'Server unreachable');
    }
    const date = parseTime(res.headers.get('Date'));
    if (date) S.serverSkew = Math.abs(date - Date.now()) > 5000 ? date - Date.now() : 0;
    if (res.status === 401) throw new ApiError(401, 'unauthorized', 'Token required');
    let body = null;
    const raw = await res.text();
    if (raw) { try { body = JSON.parse(raw); } catch (e) { body = null; } }
    if (!res.ok) {
      const msg = body && typeof body.message === 'string' ? body.message : ('HTTP ' + res.status);
      throw new ApiError(res.status, body && body.error, msg);
    }
    if (opts && opts.text) return raw;
    if (body == null) throw new ApiError(res.status, 'bad_json', 'Unexpected response from server');
    return body;
  }

  function onApiError(e) {
    if (e && e.name === 'AbortError') return true;
    if (e.status === 401) { showAuth(S.token ? 'That token was rejected.' : ''); return true; }
    if (e.status === 0) { setDown(true); return true; }
    return false;
  }

  // ------------------------------------------------------------------ init
  function init() {
    const ids = ['version', 'conn', 'connText', 'forgetToken', 'themeToggle', 'banner', 'bannerText', 'retry',
      'sources', 'sourceCount', 'server', 'auth', 'authForm', 'tokenInput', 'authError', 'noSources', 'source',
      'srcTitle', 'srcStatus', 'srcPath', 'srcMeta', 'q', 'lines', 'refresh', 'scanNow', 'wrap', 'follow', 'copy',
      'download', 'files', 'fileTabs', 'fileMeta', 'truncated', 'viewer', 'state', 'jump', 'jumpText', 'loading',
      'footVersion', 'toast'];
    ids.forEach((id) => { $[id] = document.getElementById(id); });

    // restore controls
    $.lines.value = S.lines;
    $.refresh.value = String(S.refresh);
    setPressed($.wrap, S.wrap);
    $.viewer.classList.toggle('wrap', S.wrap);
    setPressed($.follow, true);
    updateThemeButton();
    $.forgetToken.hidden = !S.token;
    const hash = hashName();
    if (hash) S.selected = hash;

    bind();
    loadHealth();
    loadInfo();
    tick();
    setInterval(tick, 1000);
    poll(true);
  }

  function bind() {
    $.themeToggle.addEventListener('click', () => {
      const next = root.getAttribute('data-theme') === 'dark' ? 'light' : 'dark';
      root.setAttribute('data-theme', next);
      lsSet('theme', next);
      updateThemeButton();
    });
    $.forgetToken.addEventListener('click', () => {
      S.token = ''; ssDel('token'); $.forgetToken.hidden = true;
      toast('Token forgotten');
      poll(true);
    });
    $.authForm.addEventListener('submit', (ev) => {
      ev.preventDefault();
      const t = $.tokenInput.value.trim();
      if (!t) return;
      S.token = t; ssSet('token', t);
      $.tokenInput.value = '';
      $.forgetToken.hidden = false;
      S.needAuth = false;
      $.auth.hidden = true;
      $.loading.hidden = false;
      loadInfo();
      poll(true);
    });
    $.retry.addEventListener('click', () => { loadHealth(); poll(true); });

    let qTimer = 0;
    $.q.addEventListener('input', () => {
      clearTimeout(qTimer);
      qTimer = setTimeout(() => {
        const v = $.q.value.slice(0, 200);
        if (v === S.q) return;
        S.q = v;
        S.follow = true; setPressed($.follow, true);
        loadSnapshot(false, true);
      }, 300);
    });
    $.q.addEventListener('keydown', (ev) => {
      if (ev.key === 'Escape' && $.q.value) { ev.preventDefault(); $.q.value = ''; $.q.dispatchEvent(new Event('input')); }
    });
    $.lines.addEventListener('change', () => {
      S.lines = $.lines.value; lsSet('lines', S.lines);
      S.follow = true; setPressed($.follow, true);
      loadSnapshot(false, true);
    });
    $.refresh.addEventListener('change', () => {
      S.refresh = Number($.refresh.value); lsSet('refresh', String(S.refresh));
      schedule();
      updateConn();
    });
    $.scanNow.addEventListener('click', scanNow);
    $.wrap.addEventListener('click', () => {
      S.wrap = !S.wrap; lsSet('wrap', S.wrap ? '1' : '0');
      setPressed($.wrap, S.wrap);
      $.viewer.classList.toggle('wrap', S.wrap);
      if (S.follow) stickBottom();
    });
    $.follow.addEventListener('click', () => {
      setFollow(!S.follow);
      if (S.follow) jumpToNewest();
    });
    $.jump.addEventListener('click', jumpToNewest);
    $.copy.addEventListener('click', copyVisible);
    $.download.addEventListener('click', onDownload);
    $.viewer.addEventListener('scroll', onViewerScroll, { passive: true });

    document.addEventListener('keydown', (ev) => {
      if (ev.key === '/' && !isTyping(ev.target) && !$.source.hidden) {
        ev.preventDefault(); $.q.focus(); $.q.select();
      }
    });
    document.addEventListener('visibilitychange', () => {
      if (document.hidden) { clearTimeout(S.timer); updateConn(); } else { poll(false); }
    });
    window.addEventListener('hashchange', () => {
      const h = hashName();
      if (h && h !== S.selected && S.sources.some((s) => s.name === h)) select(h);
    });
    try {
      matchMedia('(prefers-color-scheme: light)').addEventListener('change', () => {
        if (!lsGet('theme')) { root.setAttribute('data-theme', systemTheme()); updateThemeButton(); }
      });
    } catch (e) { /* old Safari */ }
  }

  function isTyping(t) { return t && (t.tagName === 'INPUT' || t.tagName === 'SELECT' || t.tagName === 'TEXTAREA' || t.isContentEditable); }
  function setPressed(b, on) { b.setAttribute('aria-pressed', on ? 'true' : 'false'); }
  function updateThemeButton() {
    const dark = root.getAttribute('data-theme') === 'dark';
    $.themeToggle.setAttribute('aria-label', dark ? 'Switch to light theme' : 'Switch to dark theme');
  }

  // ------------------------------------------------------------------ health / info
  async function loadHealth() {
    try {
      const h = await api('/api/v1/health');
      if (h && typeof h.version === 'string') {
        S.version = h.version;
        $.version.textContent = 'v' + h.version;
        $.version.hidden = false;
        $.footVersion.textContent = 'v' + h.version;
      }
    } catch (e) { /* surfaced by poll */ }
  }
  async function loadInfo() {
    try {
      const i = await api('/api/v1/info');
      renderInfo(i);
    } catch (e) { /* 401 handled by poll; info is optional */ }
  }
  function renderInfo(i) {
    clear($.server);
    const rows = [
      ['Server', i.version ? 'v' + i.version : null],
      ['Uptime', i.uptimeSeconds != null ? fmtDur(i.uptimeSeconds * 1000) : null],
      ['Java', i.java],
      ['OS', i.os],
      ['PID', i.pid],
      ['Config', i.configFile],
    ];
    rows.forEach(([k, v]) => {
      if (v == null || v === '') return;
      $.server.appendChild(el('dt', null, k));
      const dd = el('dd', null, v);
      dd.title = String(v);
      $.server.appendChild(dd);
    });
    $.server.hidden = !$.server.firstChild;
  }

  // ------------------------------------------------------------------ polling
  function schedule() {
    clearTimeout(S.timer);
    if (S.needAuth || document.hidden) return;
    // keep retrying while the server is down, even when auto-refresh is off
    const secs = S.down ? Math.max(S.refresh || 5, 5) : S.refresh;
    if (!secs) return;
    S.timer = setTimeout(() => poll(false), secs * 1000);
  }

  async function poll(first) {
    clearTimeout(S.timer);
    if (S.inflight) return;
    S.inflight = true;
    try {
      const data = await api('/api/v1/sources');
      S.needAuth = false;
      $.auth.hidden = true;
      S.sources = Array.isArray(data.sources) ? data.sources : [];
      setDown(false);
      renderSources();
      if (!S.sources.length) {
        showOnly('noSources');
        S.snap = null;
      } else {
        if (!S.sources.some((s) => s.name === S.selected)) S.selected = S.sources[0].name;
        showOnly('source');
        await loadSnapshot(false, first);
      }
    } catch (e) {
      if (!onApiError(e)) setDown(true, e.message);
    } finally {
      S.inflight = false;
      updateConn();
      schedule();
    }
  }

  let snapAbort = null;
  async function loadSnapshot(refresh, force) {
    const name = S.selected;
    if (!name) return;
    if (snapAbort) snapAbort.abort();
    const ctl = typeof AbortController !== 'undefined' ? new AbortController() : null;
    snapAbort = ctl;
    let url = srcUrl(name);
    if (refresh) url = withParam(url, 'refresh', 'true');
    try {
      const snap = await api(url, { signal: ctl && ctl.signal });
      if (name !== S.selected) return;
      setDown(false);
      // keep the sidebar summary in step with the snapshot we just got
      const i = S.sources.findIndex((s) => s.name === snap.name);
      if (i >= 0) { S.sources[i] = Object.assign({}, S.sources[i], pickSummary(snap)); renderSources(); }
      applySnapshot(snap, force);
    } catch (e) {
      if (e && e.name === 'AbortError') return;
      if (onApiError(e)) return;
      if (e.status === 400 && S.q) { renderSourceHead(); showState('error', 'Filter rejected', e.message); return; }
      if (e.status === 404) { poll(false); return; }
      setDown(true, e.message);
    } finally {
      if (snapAbort === ctl) snapAbort = null;
      updateConn();
    }
  }
  function pickSummary(s) {
    const o = {};
    ['status', 'error', 'scannedAt', 'nextScanAt', 'scanDurationMs', 'intervalMs', 'linesRequested', 'fileCount', 'label', 'path'].forEach((k) => { if (k in s) o[k] = s[k]; });
    // lineCount in the summary is the unfiltered count; only copy it when no filter is applied
    if (!S.q && S.lines === 'all') o.lineCount = s.lineCount;
    return o;
  }

  async function scanNow() {
    if (!S.selected) return;
    $.scanNow.classList.add('busy');
    $.scanNow.textContent = 'Scanning…';
    try {
      await loadSnapshot(true, false);
      toast('Scanned ' + (S.snap ? (S.snap.label || S.snap.name) : ''));
    } finally {
      $.scanNow.classList.remove('busy');
      $.scanNow.textContent = 'Scan now';
      schedule();
    }
  }

  function setDown(down, message) {
    const was = S.down;
    S.down = down;
    if (!down) {
      S.lastOk = Date.now();
      $.banner.hidden = true;
      if (was) toast('Reconnected');
      return;
    }
    $.banner.hidden = false;
    updateBanner(message);
    if (!S.sources.length && !S.snap) { $.loading.hidden = false; }
  }
  let bannerMsg = '';
  function updateBanner(message) {
    if (message !== undefined) bannerMsg = message || '';
    const parts = ['Cannot reach App Logger at ' + location.host + '.'];
    if (bannerMsg && bannerMsg !== 'Server unreachable') parts[0] = 'Request failed: ' + bannerMsg + '.';
    if (S.lastOk) { const d = Date.now() - S.lastOk; parts.push('Showing data from ' + new Date(S.lastOk).toLocaleTimeString() + ' (' + (d < 5000 ? 'just now' : fmtDur(Math.floor(d / 1000) * 1000) + ' ago') + ').'); }
    else parts.push('No data loaded yet.');
    parts.push('Retrying automatically.');
    $.bannerText.textContent = parts.join(' ');
  }

  function showAuth(err) {
    S.needAuth = true;
    clearTimeout(S.timer);
    showOnly('auth');
    $.authError.hidden = !err;
    $.authError.textContent = err || '';
    if (err) { S.token = ''; ssDel('token'); $.forgetToken.hidden = true; }
    setTimeout(() => $.tokenInput.focus(), 0);
    updateConn();
  }

  function showOnly(which) {
    ['auth', 'noSources', 'source', 'loading'].forEach((k) => { $[k].hidden = k !== which; });
    document.body.classList.toggle('locked', which === 'auth');
  }

  // ------------------------------------------------------------------ connection indicator + relative times (1 Hz)
  function updateConn() {
    const c = $.conn;
    c.classList.remove('live', 'paused', 'down');
    let text;
    if (S.needAuth) { text = 'Locked'; c.classList.add('paused'); }
    else if (S.down) { text = 'Offline'; c.classList.add('down'); }
    else if (document.hidden) { text = 'Paused (tab hidden)'; c.classList.add('paused'); }
    else if (!S.refresh) { text = 'Auto-refresh off'; c.classList.add('paused'); }
    else { text = 'Live · every ' + S.refresh + 's'; c.classList.add('live'); }
    $.connText.textContent = text;
    c.title = text;
  }
  function tick() {
    if (!$.sources) return;
    // sidebar "scanned … ago"
    $.sources.querySelectorAll('[data-scanned]').forEach((n) => {
      n.textContent = ago(n.getAttribute('data-scanned') || null);
    });
    renderMeta();
    if (S.down) updateBanner();
  }

  // ------------------------------------------------------------------ sidebar
  function renderSources() {
    const list = $.sources;
    const focusedName = document.activeElement && document.activeElement.getAttribute('data-name');
    clear(list);
    $.sourceCount.textContent = S.sources.length ? String(S.sources.length) : '';
    if (!S.sources.length) list.appendChild(el('li', 'none', 'None configured'));
    S.sources.forEach((s) => {
      const li = el('li');
      const b = el('button', 'src-item');
      b.type = 'button';
      b.setAttribute('data-name', s.name);
      if (s.name === S.selected) b.setAttribute('aria-current', 'true');
      b.appendChild(el('span', 'src-label', s.label || s.name));
      b.appendChild(statusEl(s.status));
      b.appendChild(el('span', 'src-name', s.name));
      const stats = el('span', 'src-stats');
      if (s.status === 'ok') {
        stats.appendChild(document.createTextNode(plural(s.fileCount || 0, 'file') + ' · ' + plural(s.lineCount || 0, 'line') + ' · '));
      } else if (s.status === 'missing') {
        stats.appendChild(document.createTextNode('waiting for file · '));
      } else if (s.status === 'error') {
        stats.appendChild(document.createTextNode('scan failed · '));
      }
      const t = el('span', null, s.scannedAt ? ago(s.scannedAt) : 'not scanned yet');
      if (s.scannedAt) t.setAttribute('data-scanned', s.scannedAt);
      stats.appendChild(t);
      b.appendChild(stats);
      b.title = s.path || '';
      b.addEventListener('click', () => select(s.name));
      li.appendChild(b);
      list.appendChild(li);
      if (focusedName === s.name) b.focus();
    });
  }
  function statusEl(status) {
    const st = ['ok', 'missing', 'error', 'pending'].includes(status) ? status : 'pending';
    const n = el('span', 'status ' + st, st);
    return n;
  }

  function select(name) {
    if (name === S.selected && S.snap && S.snap.name === name) return;
    S.selected = name;
    lsSet('source', name);
    try { history.replaceState(null, '', '#' + encodeURIComponent(name)); } catch (e) { /* ignore */ }
    S.snap = null; S.pendingSnap = null; S.fileIdx = 0; S.renderKey = '';
    S.follow = true; setPressed($.follow, true);
    renderSources();
    const s = S.sources.find((x) => x.name === name);
    if (s) { S.snap = Object.assign({ files: null }, s); renderSourceHead(); }
    clear($.viewer);
    showState('pending', 'Loading…', '');
    loadSnapshot(false, true);
  }

  // ------------------------------------------------------------------ snapshot rendering
  function snapKey(snap) {
    const f = (snap.files || []).map((x) => (x.file || '') + ':' + x.lineCount + ':' + (x.size || 0) + ':' + (x.modifiedAt || '') + ':' + (x.lines && x.lines.length ? x.lines[x.lines.length - 1].length : 0));
    return [snap.status, snap.error || '', f.join('|')].join('#');
  }

  function applySnapshot(snap, force) {
    const prevName = S.snap && S.snap.name;
    const key = snapKey(snap);
    const changed = key !== S.renderKey;
    if (!force && changed && !S.follow && S.snap && S.snap.files && prevName === snap.name && snap.status === 'ok') {
      // user is reading older lines: do not yank the view, offer a jump instead
      S.pendingSnap = snap;
      S.snap = Object.assign({}, S.snap, pickSummary(snap));
      renderSourceHead();
      $.jumpText.textContent = 'New lines · Jump to newest';
      $.jump.hidden = false;
      return;
    }
    S.snap = snap;
    S.pendingSnap = null;
    renderSourceHead();
    if (changed || force) {
      S.renderKey = key;
      renderBody(!force && prevName === snap.name);
    }
  }

  function renderSourceHead() {
    const s = S.snap;
    if (!s) return;
    $.srcTitle.textContent = s.label || s.name;
    const st = statusEl(s.status);
    $.srcStatus.className = st.className;
    $.srcStatus.textContent = st.textContent;
    $.srcPath.textContent = s.path || '';
    document.title = (s.label || s.name) + ' · App Logger';
    // lines selector: options above the configured cap are equivalent to "All"
    const cap = s.linesRequested;
    Array.from($.lines.options).forEach((o) => {
      if (o.value === 'all') { o.textContent = cap ? 'All (' + fmtNum(cap) + ')' : 'All'; return; }
      o.disabled = !!cap && Number(o.value) > cap;
    });
    $.lines.value = (cap && S.lines !== 'all' && Number(S.lines) > cap) ? 'all' : S.lines;
    const ok = s.status === 'ok';
    [$.q, $.lines, $.wrap, $.follow, $.copy].forEach((n) => { n.disabled = !ok; });
    $.download.setAttribute('aria-disabled', ok ? 'false' : 'true');
    if (!ok) $.download.removeAttribute('href');
    updateDownloadHref();
    renderMeta();
  }

  function renderMeta() {
    const s = S.snap;
    if (!s || $.source.hidden) return;
    const m = $.srcMeta;
    clear(m);
    const add = (label, value) => {
      if (m.firstChild) m.appendChild(el('span', 'sep', '·'));
      m.appendChild(document.createTextNode(label));
      if (value != null) m.appendChild(el('b', null, value));
    };
    if (s.status === 'pending' || !s.scannedAt) add('Waiting for first scan', null);
    else add('Scanned ', ago(s.scannedAt));
    if (s.nextScanAt) add('next scan ', until(s.nextScanAt));
    if (s.intervalMs) add('every ', fmtDur(s.intervalMs));
    if (s.scanDurationMs != null && s.status === 'ok') add('took ', fmtDur(s.scanDurationMs));
    const t = parseTime(s.scannedAt);
    m.title = t ? 'Last scan: ' + localTime(s.scannedAt) : '';
  }

  function renderBody(incremental) {
    const s = S.snap;
    $.jump.hidden = true;
    renderFileTabs();
    if (s.status === 'missing') {
      hideFileUi();
      clear($.viewer);
      showState('missing', 'Waiting for the file to appear',
        'Nothing matches ' + (s.path || 'the configured path') + ' yet. App Logger checks again ' +
        (s.nextScanAt ? until(s.nextScanAt) : 'on the next scan') + ' and starts tailing as soon as it exists.');
      return;
    }
    if (s.status === 'error') {
      hideFileUi();
      clear($.viewer);
      showState('error', 'Could not read this source', 'The last scan failed. App Logger keeps retrying on schedule.', s.error || 'Unknown error');
      return;
    }
    if (s.status === 'pending' || !Array.isArray(s.files)) {
      hideFileUi();
      clear($.viewer);
      showState('pending', 'First scan in progress', 'Lines appear here as soon as the first scan finishes.');
      return;
    }
    if (!s.files.length) {
      hideFileUi();
      clear($.viewer);
      showState('missing', 'No files', 'This source resolved to no readable files.');
      return;
    }
    if (S.fileIdx >= s.files.length) S.fileIdx = 0;
    const f = s.files[S.fileIdx];
    renderFileMeta(f);
    if (f.error) {
      clear($.viewer);
      showState('error', 'Could not read this file', '', f.error);
      return;
    }
    const lines = Array.isArray(f.lines) ? f.lines : [];
    if (!lines.length) {
      clear($.viewer);
      if (S.q) showState('empty', 'No matching lines', 'No line in the last ' + fmtNum(s.linesRequested) + ' contains “' + S.q + '”.');
      else showState('empty', 'File is empty', 'The file exists but has no lines yet.');
      return;
    }
    $.state.hidden = true;
    renderLines(lines, incremental);
  }

  function hideFileUi() {
    $.files.hidden = true; $.fileMeta.hidden = true; $.truncated.hidden = true;
  }

  function renderFileTabs() {
    const s = S.snap;
    const files = (s && Array.isArray(s.files)) ? s.files : [];
    if (files.length < 2) { $.files.hidden = true; clear($.fileTabs); return; }
    $.files.hidden = false;
    clear($.fileTabs);
    if (S.fileIdx >= files.length) S.fileIdx = 0;
    files.forEach((f, i) => {
      const b = el('button', 'tab');
      b.type = 'button';
      b.setAttribute('role', 'tab');
      b.id = 'tab-' + i;
      b.setAttribute('aria-controls', 'viewer');
      const sel = i === S.fileIdx;
      b.setAttribute('aria-selected', sel ? 'true' : 'false');
      b.tabIndex = sel ? 0 : -1;
      b.appendChild(el('span', null, baseName(f.file)));
      b.appendChild(el('span', 'n', fmtNum(f.lineCount)));
      if (f.truncated || f.error) { const d = el('span', 'warn-dot'); d.title = f.error ? 'Read error' : 'Truncated'; b.appendChild(d); }
      b.title = f.file || '';
      b.addEventListener('click', () => selectFile(i));
      b.addEventListener('keydown', (ev) => {
        let j = -1;
        if (ev.key === 'ArrowRight') j = (i + 1) % files.length;
        else if (ev.key === 'ArrowLeft') j = (i - 1 + files.length) % files.length;
        else if (ev.key === 'Home') j = 0;
        else if (ev.key === 'End') j = files.length - 1;
        if (j >= 0) { ev.preventDefault(); selectFile(j); const t = document.getElementById('tab-' + j); if (t) t.focus(); }
      });
      $.fileTabs.appendChild(b);
    });
    $.viewer.setAttribute('aria-labelledby', 'tab-' + S.fileIdx);
  }
  function selectFile(i) {
    if (i === S.fileIdx) return;
    S.fileIdx = i;
    if (S.pendingSnap) { S.snap = S.pendingSnap; S.pendingSnap = null; }
    S.follow = true; setPressed($.follow, true);
    S.renderKey = snapKey(S.snap);
    renderBody(false);
  }
  function baseName(p) {
    if (!p) return '(unknown)';
    const parts = String(p).split(/[\\/]/);
    return parts[parts.length - 1] || p;
  }

  function renderFileMeta(f) {
    const m = $.fileMeta;
    clear(m);
    m.hidden = false;
    const item = (k, v, cls) => {
      const span = el('span');
      span.appendChild(el('span', 'k', k));
      const val = el('span', cls || null, v);
      span.appendChild(val);
      m.appendChild(span);
      return val;
    };
    item('File', f.file || '–', 'path');
    item('Size', fmtBytes(f.size));
    const mod = item('Modified', f.modifiedAt ? ago(f.modifiedAt) : '–');
    if (f.modifiedAt) mod.title = localTime(f.modifiedAt);
    item('Lines', fmtNum(f.lineCount) + (S.q ? ' matching' : ''));
    if (f.truncated) {
      $.truncated.hidden = false;
      $.truncated.textContent = 'Scan limit reached: the last ' + fmtNum(S.snap.linesRequested) +
        ' lines did not fit in the bytes App Logger reads from the end of this file (max-scan-bytes). Showing the ' +
        fmtNum(f.lineCount) + ' complete lines that did.';
    } else {
      $.truncated.hidden = true;
    }
  }

  // ------------------------------------------------------------------ lines
  const LEVEL_RE = /\b(ERROR|SEVERE|FATAL|CRITICAL|WARN|WARNING|INFO|DEBUG|TRACE|FINE|FINER|FINEST)\b/;
  const CONT_RE = /^(\s|Caused by: |Suppressed: |[\w$]+(\.[\w$]+)+(Exception|Error|Throwable)\b)/;
  function levelOf(tok) {
    switch (tok) {
      case 'ERROR': case 'SEVERE': case 'FATAL': case 'CRITICAL': return 'error';
      case 'WARN': case 'WARNING': return 'warn';
      case 'INFO': return 'info';
      default: return 'debug';
    }
  }

  function renderLines(lines, incremental) {
    const v = $.viewer;
    const prevLast = incremental && v.lastElementChild ? v.lastElementChild.getAttribute('data-sig') : null;
    const gw = String(lines.length).length;
    v.style.setProperty('--gw', (gw + 2.5) + 'ch');
    const frag = document.createDocumentFragment();
    let level = null;   // carried to continuation lines (stack traces)
    let freshFrom = -1;
    const q = S.q ? S.q.toLowerCase() : '';
    for (let i = 0; i < lines.length; i++) {
      const text = typeof lines[i] === 'string' ? lines[i] : String(lines[i]);
      const row = el('div', 'ln');
      const no = el('span', 'no', i + 1);
      no.setAttribute('aria-hidden', 'true');
      row.appendChild(no);
      const tx = el('span', 'tx');
      const m = LEVEL_RE.exec(text.length > 400 ? text.slice(0, 400) : text);
      const cont = !m && CONT_RE.test(text);
      if (m) level = levelOf(m[1]);
      else if (!cont) level = null;
      if (m) {
        appendHighlighted(tx, text.slice(0, m.index), q);
        const lv = el('span', 'lv lv-' + level);
        appendHighlighted(lv, m[1], q);
        tx.appendChild(lv);
        appendHighlighted(tx, text.slice(m.index + m[1].length), q);
      } else {
        appendHighlighted(tx, text, q);
      }
      if (level === 'error' || level === 'warn') row.classList.add('l-' + level);
      if (cont) row.classList.add('cont');
      row.appendChild(tx);
      frag.appendChild(row);
    }
    // mark lines that are new since the last render (sig = text of the previous newest line)
    if (prevLast != null) {
      for (let i = lines.length - 1; i >= 0; i--) {
        if (String(lines[i]) === prevLast) { freshFrom = i + 1; break; }
      }
    }
    const rows = frag.children;
    if (rows.length) {
      const last = rows[rows.length - 1];
      last.classList.add('newest');
      last.setAttribute('data-sig', String(lines[lines.length - 1]));
      if (freshFrom > 0 && freshFrom < rows.length && rows.length - freshFrom <= 50) {
        for (let i = freshFrom; i < rows.length; i++) rows[i].classList.add('fresh');
      }
    }
    clear(v);
    v.appendChild(frag);
    if (S.follow) stickBottom();
  }

  /** Append text to parent, wrapping case-insensitive matches of q in <mark>. Text nodes only. */
  function appendHighlighted(parent, text, q) {
    if (!text) return;
    if (!q) { parent.appendChild(document.createTextNode(text)); return; }
    const lower = text.toLowerCase();
    let pos = 0;
    // toLowerCase can change length for a few code points; fall back to plain text then
    if (lower.length !== text.length) { parent.appendChild(document.createTextNode(text)); return; }
    for (;;) {
      const at = lower.indexOf(q, pos);
      if (at < 0) break;
      if (at > pos) parent.appendChild(document.createTextNode(text.slice(pos, at)));
      parent.appendChild(el('mark', null, text.slice(at, at + q.length)));
      pos = at + q.length;
    }
    if (pos < text.length) parent.appendChild(document.createTextNode(text.slice(pos)));
  }

  function showState(kind, title, body, msg) {
    const st = $.state;
    clear(st);
    const g = el('div', 'glyph ' + kind);
    g.setAttribute('aria-hidden', 'true');
    st.appendChild(g);
    st.appendChild(el('h2', null, title));
    if (body) st.appendChild(el('p', null, body));
    if (msg) st.appendChild(el('div', 'msg', msg));
    st.hidden = false;
    $.jump.hidden = true;
  }

  // ------------------------------------------------------------------ follow / scroll
  let programmatic = false;
  function stickBottom() {
    programmatic = true;
    $.viewer.scrollTop = $.viewer.scrollHeight;
    requestAnimationFrame(() => { programmatic = false; });
  }
  function onViewerScroll() {
    if (programmatic) return;
    const v = $.viewer;
    const atBottom = v.scrollHeight - v.scrollTop - v.clientHeight < 24;
    if (atBottom !== S.follow) setFollow(atBottom);
    if (atBottom && S.pendingSnap) applyPending();
  }
  function setFollow(on) {
    S.follow = on;
    setPressed($.follow, on);
    if (on) { $.jump.hidden = true; }
    else if ($.state.hidden && $.viewer.firstChild) {
      $.jumpText.textContent = S.pendingSnap ? 'New lines · Jump to newest' : 'Jump to newest';
      $.jump.hidden = false;
    }
  }
  function applyPending() {
    const p = S.pendingSnap;
    S.pendingSnap = null;
    if (!p) return;
    S.snap = p;
    S.renderKey = snapKey(p);
    renderSourceHead();
    renderBody(true);
  }
  function jumpToNewest() {
    S.follow = true; setPressed($.follow, true);
    $.jump.hidden = true;
    if (S.pendingSnap) applyPending();
    stickBottom();
    $.viewer.focus({ preventScroll: true });
  }

  // ------------------------------------------------------------------ copy / download
  function currentLines() {
    const s = S.snap;
    if (!s || !Array.isArray(s.files) || !s.files[S.fileIdx]) return [];
    const l = s.files[S.fileIdx].lines;
    return Array.isArray(l) ? l : [];
  }
  async function copyVisible() {
    const lines = currentLines();
    if (!lines.length) { toast('Nothing to copy'); return; }
    const text = lines.join('\n') + '\n';
    try {
      if (navigator.clipboard && window.isSecureContext) await navigator.clipboard.writeText(text);
      else legacyCopy(text);
      toast('Copied ' + plural(lines.length, 'line'));
    } catch (e) {
      try { legacyCopy(text); toast('Copied ' + plural(lines.length, 'line')); } catch (e2) { toast('Copy failed: clipboard not available'); }
    }
  }
  function legacyCopy(text) {
    const ta = el('textarea');
    ta.value = text;
    ta.setAttribute('readonly', '');
    ta.className = 'sr-only';
    document.body.appendChild(ta);
    ta.select();
    const ok = document.execCommand('copy');
    document.body.removeChild(ta);
    if (!ok) throw new Error('copy failed');
  }
  function textUrl() { return S.selected ? srcUrl(S.selected, '/text') : '#'; }
  function updateDownloadHref() {
    // Without a token a plain link is the most robust download (no blob: URL needed).
    if (!S.snap || S.snap.status !== 'ok') { $.download.removeAttribute('href'); return; }
    $.download.setAttribute('href', textUrl());
    $.download.setAttribute('download', (S.selected || 'applogger') + '.log');
  }
  async function onDownload(ev) {
    if (!S.selected || $.download.getAttribute('aria-disabled') === 'true') { ev.preventDefault(); return; }
    updateDownloadHref();
    if (!S.token) return; // let the browser follow the link
    ev.preventDefault();
    try {
      const text = await api(textUrl(), { text: true });
      const blob = new Blob([text], { type: 'text/plain;charset=utf-8' });
      const url = URL.createObjectURL(blob);
      const a = el('a');
      a.href = url;
      a.download = S.selected + '.log';
      a.className = 'sr-only';
      document.body.appendChild(a);
      a.click();
      document.body.removeChild(a);
      setTimeout(() => URL.revokeObjectURL(url), 10000);
    } catch (e) {
      if (!onApiError(e)) toast('Download failed: ' + e.message);
    }
  }
})();
