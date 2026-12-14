/* Sarah home base dashboard. Plain JS, no libraries, no build step. Read-only. */
'use strict';
(function () {
  const $app = document.getElementById('app');
  const $dot = document.getElementById('status-dot');

  const C = {
    hr: '#3ddc84', rmssd: '#f6c343', sdnn: '#4fc3f7', stress: '#ffa94d', breaths: '#5eead4',
    breathsReRead: '#b9f6ea', breathsChest: '#fde68a', load: '#ff8a65', pelvic: '#c084fc', glucose: '#f472b6', bp: '#ef4444',
    bpDia: '#fca5a5', weight: '#a78bfa', spo2: '#38bdf8', text: '#e6edf3', muted: '#8b9aa7',
    grid: '#1c2731', bg: '#0c1218',
  };
  const FONT = '13px system-ui, -apple-system, "Segoe UI", Roboto, sans-serif';
  const isPhone = () => window.matchMedia('(max-width: 720px)').matches;
  const isNarrow = () => window.matchMedia('(max-width: 1200px)').matches;

  /* ------------------------------------------------------------------ helpers */
  function h(tag, attrs) {
    const e = document.createElement(tag);
    if (attrs) {
      for (const k in attrs) {
        const v = attrs[k];
        if (v == null || v === false) continue;
        if (k === 'class') e.className = v;
        else if (k === 'style') e.style.cssText = v;
        else if (k.startsWith('on') && typeof v === 'function') e.addEventListener(k.slice(2), v);
        else e.setAttribute(k, v === true ? '' : v);
      }
    }
    for (let i = 2; i < arguments.length; i++) add(e, arguments[i]);
    return e;
  }
  function add(e, c) {
    if (c == null || c === false) return;
    if (Array.isArray(c)) { c.forEach((x) => add(e, x)); return; }
    e.append(c instanceof Node ? c : document.createTextNode(String(c)));
  }
  function rc(el) { el.replaceChildren(); for (let i = 1; i < arguments.length; i++) add(el, arguments[i]); return el; }
  const ok = (v) => v != null && typeof v === 'number' && isFinite(v);
  function n0(v) { return ok(v) ? Math.round(v).toLocaleString('en-US') : '—'; }
  function f1(v) { return ok(v) ? v.toFixed(1) : '—'; }
  function n1(v) { return ok(v) ? (Math.abs(v) >= 100 ? Math.round(v).toLocaleString('en-US') : v.toFixed(1)) : '—'; }
  function fmtTime(t, secs) {
    return new Date(t).toLocaleTimeString('en-US', secs ? { hour: 'numeric', minute: '2-digit', second: '2-digit' } : { hour: 'numeric', minute: '2-digit' });
  }
  function sameYear(t) { return new Date(t).getFullYear() === new Date().getFullYear(); }
  function fmtDay(t) {
    const o = { weekday: 'short', month: 'short', day: 'numeric' };
    if (!sameYear(t)) o.year = 'numeric';
    return new Date(t).toLocaleDateString('en-US', o);
  }
  function fmtDate(t, withYear) {
    const o = { month: 'short', day: 'numeric' };
    if (withYear || !sameYear(t)) o.year = 'numeric';
    return new Date(t).toLocaleDateString('en-US', o);
  }
  function fmtDayLong(t) {
    const o = { weekday: 'long', month: 'long', day: 'numeric' };
    if (!sameYear(t)) o.year = 'numeric';
    return new Date(t).toLocaleDateString('en-US', o);
  }
  function sameDay(a, b) { return new Date(a).toDateString() === new Date(b).toDateString(); }
  function fmtSpan(a, b) {
    if (!ok(a)) return '';
    if (!ok(b)) return fmtTime(a) + ' (no end time)';
    if (sameDay(a, b)) return fmtTime(a) + ' – ' + fmtTime(b);
    return fmtTime(a) + ' – ' + fmtDay(b) + ' ' + fmtTime(b);
  }
  function fmtDur(min) {
    if (!ok(min)) return '—';
    const m = Math.round(min);
    if (m < 60) return m + ' min';
    const hh = Math.floor(m / 60), mm = m % 60;
    return mm ? hh + ' h ' + mm + ' min' : hh + ' h';
  }
  function fmtSpanMs(ms) {
    const s = Math.round(ms / 1000);
    if (s < 90) return s + ' sec';
    return fmtDur(ms / 60000);
  }
  function ago(t) {
    if (!ok(t)) return 'never';
    const s = (Date.now() - t) / 1000;
    if (s < 60) return 'just now';
    const m = Math.floor(s / 60);
    if (m < 60) return m + ' min ago';
    const hr = Math.floor(m / 60);
    if (hr < 24) return hr + ' h ago';
    const d = Math.floor(hr / 24);
    if (d === 1) return 'yesterday';
    if (d < 30) return d + ' days ago';
    return fmtDate(t);
  }
  function humanKey(k) {
    const s = String(k).replace(/[_-]+/g, ' ').replace(/([a-z0-9])([A-Z])/g, '$1 $2').toLowerCase();
    return s.charAt(0).toUpperCase() + s.slice(1);
  }
  function lowerBound(arr, x) {
    let lo = 0, hi = arr.length;
    while (lo < hi) { const m = (lo + hi) >> 1; if (arr[m] < x) lo = m + 1; else hi = m; }
    return lo;
  }
  function nearestIdx(arr, x) {
    if (!arr.length) return -1;
    let i = lowerBound(arr, x);
    if (i >= arr.length) i = arr.length - 1;
    if (i > 0 && Math.abs(arr[i - 1] - x) <= Math.abs(arr[i] - x)) i--;
    return i;
  }
  function niceStep(range, count) {
    if (!(range > 0)) return 1;
    const raw = range / Math.max(1, count);
    const p = Math.pow(10, Math.floor(Math.log10(raw)));
    const f = raw / p;
    return (f <= 1 ? 1 : f <= 2 ? 2 : f <= 5 ? 5 : 10) * p;
  }
  function niceRange(lo, hi, count, fixLo, fixHi) {
    if (!ok(lo) || !ok(hi)) { lo = 0; hi = 1; }
    if (hi - lo < 1e-9) { lo -= 1; hi += 1; }
    const pad = (hi - lo) * 0.08;
    let a = ok(fixLo) ? fixLo : lo - pad, b = ok(fixHi) ? fixHi : hi + pad;
    const step = niceStep(b - a, count);
    if (!ok(fixLo)) a = Math.floor(a / step) * step;
    if (!ok(fixHi)) b = Math.ceil(b / step) * step;
    return { lo: a, hi: b, step };
  }
  function fitCanvas(cv, w, hgt) {
    const dpr = Math.min(window.devicePixelRatio || 1, 4);
    const W = Math.round(w * dpr), H = Math.round(hgt * dpr);
    if (cv.width !== W) cv.width = W;
    if (cv.height !== H) cv.height = H;
    cv.style.width = w + 'px';
    cv.style.height = hgt + 'px';
    const ctx = cv.getContext('2d');
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    return ctx;
  }
  function hexA(hex, a) {
    const n = parseInt(hex.slice(1), 16);
    return 'rgba(' + (n >> 16 & 255) + ',' + (n >> 8 & 255) + ',' + (n & 255) + ',' + a + ')';
  }
  function highlight(text, q) {
    text = String(text == null ? '' : text);
    if (!q) return [text];
    const out = [];
    const lower = text.toLowerCase(), ql = q.toLowerCase();
    let i = 0, j;
    while ((j = lower.indexOf(ql, i)) !== -1) {
      if (j > i) out.push(text.slice(i, j));
      out.push(h('mark', null, text.slice(j, j + q.length)));
      i = j + q.length;
    }
    if (i < text.length) out.push(text.slice(i));
    return out;
  }

  const CAT = { general: '#4fc3f7', sleep: '#818cf8', solo: '#c084fc', enema: '#5eead4', walk: '#3ddc84', exercise: '#3ddc84', work: '#ffa94d' };
  const PAL = ['#4fc3f7', '#818cf8', '#c084fc', '#5eead4', '#ffa94d', '#f472b6', '#a3e635', '#f6c343'];
  function catColor(c) {
    const k = String(c || '').toLowerCase();
    if (CAT[k]) return CAT[k];
    let x = 0;
    for (let i = 0; i < k.length; i++) x = (x * 31 + k.charCodeAt(i)) | 0;
    return PAL[Math.abs(x) % PAL.length];
  }
  function catChip(c) {
    const col = catColor(c);
    return h('span', { class: 'chip', style: 'background:' + hexA(col, 0.14) + ';color:' + col + ';border-color:' + hexA(col, 0.35) }, c || 'Uncategorized');
  }
  function badges(s) {
    return h('div', { class: 'badges' },
      s.hasEcg && h('span', { class: 'badge ecg', title: 'Raw heart signal (ECG) stored' }, 'ECG'),
      s.hasPelvic && h('span', { class: 'badge pelvic', title: 'Pelvic pressure stored' }, 'Pelvic'),
      s.hasEmg && h('span', { class: 'badge emg', title: 'Muscle signal (EMG) stored' }, 'EMG'));
  }

  /* ------------------------------------------------------------------ API */
  async function api(path, opts) {
    let r;
    try {
      r = await fetch(path, Object.assign({ headers: { Accept: 'application/json' }, cache: 'no-store' }, opts || {}));
    } catch (e) {
      setDot(false);
      throw new Error("Can't reach the home base. Is the PC on and connected to Tailscale?");
    }
    setDot(true);
    if (!r.ok) {
      let msg = '';
      try { const j = await r.json(); msg = j.error || j.message || ''; } catch (e) { /* not JSON */ }
      if (r.status === 404) throw new Error("The home base doesn't have that." + (msg && msg !== 'not found' ? ' (' + msg + ')' : ''));
      throw new Error('The home base hit a problem (error ' + r.status + (msg ? ': ' + msg : '') + ').');
    }
    try { return await r.json(); } catch (e) { throw new Error('The home base sent back something unreadable.'); }
  }
  function loadingEl(text) {
    return h('div', { class: 'loading' }, h('span', { class: 'spinner' }), text || 'Loading…');
  }
  function errorEl(err, retry) {
    return h('div', { class: 'card msg err', role: 'alert' },
      h('div', { class: 'err-text' }, h('b', null, 'Could not load this. '), (err && err.message) || String(err)),
      retry && h('button', { class: 'btn', onclick: retry }, 'Try again'));
  }

  /* ------------------------------------------------------------------ status dot */
  let lastStatus = null;
  function setDot(up) {
    const label = up ? 'Home base is answering' : "Home base isn't answering";
    $dot.className = 'status-dot ' + (up ? 'ok' : 'bad');
    $dot.title = label;
    $dot.setAttribute('aria-label', label);
  }
  async function pollStatus() {
    try { lastStatus = await api('/api/status'); } catch (e) { setDot(false); }
  }
  pollStatus();
  setInterval(pollStatus, 30000);

  /* ------------------------------------------------------------------ router */
  let cleanups = [];
  let token = 0;
  let prevHash = null;
  const scrollMem = {};
  const onCleanup = (fn) => cleanups.push(fn);

  function route() {
    const hash = location.hash || '#/';
    if (prevHash != null) scrollMem[prevHash] = window.scrollY;
    const backToList = prevHash && prevHash.startsWith('#/session/') && hash === '#/';
    prevHash = hash;
    cleanups.forEach((f) => { try { f(); } catch (e) { /* ignore */ } });
    cleanups = [];
    const my = ++token;
    const alive = () => my === token;
    const parts = hash.replace(/^#\/?/, '').split('/').filter(Boolean);
    const page = parts[0] || '';
    const navKey = { '': 'sessions', session: 'sessions', trends: 'trends', sarah: 'sarah', home: 'home' }[page];
    document.querySelectorAll('.nav a').forEach((a) => {
      const on = a.dataset.nav === navKey;
      a.classList.toggle('on', on);
      if (on) a.setAttribute('aria-current', 'page'); else a.removeAttribute('aria-current');
    });
    const onNav = document.querySelector('.nav a.on');
    if (onNav && onNav.scrollIntoView) onNav.scrollIntoView({ block: 'nearest', inline: 'nearest' });
    window.scrollTo(0, 0);
    const restore = () => { if (backToList && scrollMem['#/']) window.scrollTo(0, scrollMem['#/']); };
    if (page === '') viewSessions(alive, restore);
    else if (page === 'session' && parts[1]) viewSession(decodeURIComponent(parts.slice(1).join('/')), alive);
    else if (page === 'trends') viewTrends(alive);
    else if (page === 'sarah') viewSarah(alive);
    else if (page === 'home') viewHome(alive);
    else {
      document.title = 'Not found · Sarah home base';
      rc($app, h('div', { class: 'card msg' }, "That page doesn't exist. ", h('a', { href: '#/' }, 'Go to sessions')));
    }
  }
  window.addEventListener('hashchange', route);

  /* ================================================================== SESSIONS */
  let catFilter = sessionStorage.getItem('cat') || 'All';

  async function viewSessions(alive, restore) {
    document.title = 'Sessions · Sarah home base';
    const head = h('div', { class: 'page-head' }, h('div', null, h('h1', null, 'Sessions'), h('div', { class: 'sub' }, 'Recorded by Sarah Monitor and synced here')));
    rc($app, head, loadingEl('Loading sessions…'));
    let data;
    try { data = await api('/api/sessions'); } catch (e) {
      if (alive()) rc($app, head, errorEl(e, route));
      return;
    }
    if (!alive()) return;
    const list = (data && data.sessions) || [];
    head.querySelector('.sub').textContent = list.length
      ? list.length + (list.length === 1 ? ' session' : ' sessions') + ' stored · newest first'
      : 'Recorded by Sarah Monitor and synced here';
    if (!list.length) {
      rc($app, head, h('div', { class: 'card msg' }, 'No sessions yet. They show up here after Sarah Monitor syncs with the home base.'));
      return;
    }
    const counts = {};
    list.forEach((s) => { const c = s.category || 'Uncategorized'; counts[c] = (counts[c] || 0) + 1; });
    const cats = Object.keys(counts).sort((a, b) => counts[b] - counts[a] || a.localeCompare(b));
    if (catFilter !== 'All' && !counts[catFilter]) catFilter = 'All';
    const filters = h('div', { class: 'filters', role: 'toolbar', 'aria-label': 'Filter by category' });
    const grid = h('div', { class: 'sess-grid' });
    function drawFilters() {
      rc(filters, ...['All'].concat(cats).map((c) =>
        h('button', {
          class: 'btn' + (c === catFilter ? ' on' : ''), 'aria-pressed': String(c === catFilter),
          onclick: () => { catFilter = c; sessionStorage.setItem('cat', c); drawFilters(); drawGrid(); },
        }, c, h('span', { class: 'count' }, c === 'All' ? list.length : counts[c]))));
    }
    function drawGrid() {
      const shown = list.filter((s) => catFilter === 'All' || (s.category || 'Uncategorized') === catFilter);
      rc(grid, ...shown.map(sessionCard));
    }
    drawFilters();
    drawGrid();
    rc($app, head, filters, grid);
    restore && restore();
  }

  function sessionCard(s) {
    const stat = (v, unit, label) => h('div', { class: 'stat' }, h('div', { class: 'v' }, v, unit && v !== '—' && h('small', null, unit)), h('div', { class: 'l' }, label));
    return h('a', { class: 'card sess-card', href: '#/session/' + encodeURIComponent(s.id) },
      h('div', { class: 'sess-top' },
        h('div', null,
          h('div', { class: 'sess-title' }, s.title || 'Session'),
          h('div', { class: 'sess-when' }, [ok(s.start) ? fmtDay(s.start) : null, fmtSpan(s.start, s.end), fmtDur(s.durationMin)].filter(Boolean).join(' · '))),
        catChip(s.category)),
      h('div', { class: 'sess-stats' },
        stat(n0(s.avgHr), 'bpm', 'Avg heart rate'),
        stat(n1(s.rmssd), 'ms', 'RMSSD'),
        stat(n1(s.breathsAvg), '/min', 'Breathing'),
        stat(n0(s.markers), null, 'Markers')),
      h('div', { class: 'sess-foot' }, badges(s),
        h('span', { class: 'small muted' }, ok(s.syncedAt) ? 'Synced ' + ago(s.syncedAt) : '', s.revision > 1 ? ' · updated ' + (s.revision - 1) + '×' : '')));
  }

  /* ================================================================== ONE SESSION */
  async function viewSession(id, alive) {
    document.title = 'Session · Sarah home base';
    const back = h('a', { class: 'btn back-link', href: '#/' }, '‹ All sessions');
    rc($app, back, loadingEl('Loading session…'));
    let d;
    try { d = await api('/api/sessions/' + encodeURIComponent(id)); } catch (e) {
      if (alive()) rc($app, back, errorEl(e, route));
      return;
    }
    if (!alive()) return;
    try { renderSession(d, back); } catch (e) {
      console.error(e);
      rc($app, back, errorEl(new Error('This session has data the page could not draw. ' + e.message), route));
    }
  }

  /** The pressure chart's subtitle: what share was usable, and why the rest wasn't. */
  function pressureUnit(p) {
    if (!p || !ok(p.samples)) return 'mmHg above resting';
    const why = Object.keys(p.excluded || {}).map((k) => k.toLowerCase() + ' ' + p.excluded[k]).join(', ');
    return 'mmHg above resting · ' + (p.usableSamples === 0 ? 'no usable pressure' : p.usablePct + '% usable') + (why ? ' · not usable: ' + why + ' samples' : '');
  }

  function renderSession(d, back) {
    const s = d.session || {};
    const rep = d.report || {};
    const ser = d.series || {};
    const t = Array.isArray(ser.t) ? ser.t : [];
    const markers = (d.markers || []).filter((m) => m && ok(m.t)).slice().sort((a, b) => a.t - b.t);
    const talk = (d.talk || []).filter((x) => x && ok(x.t)).slice().sort((a, b) => a.t - b.t);
    const events = (d.sensorEvents || []).filter((x) => x && ok(x.t)).slice().sort((a, b) => a.t - b.t);
    document.title = (s.title || 'Session') + ' · Sarah home base';

    /* ---- header ---- */
    const head = h('div', { class: 'sess-head' },
      h('div', null,
        h('h1', null, s.title || 'Session'),
        h('div', { class: 'meta' },
          ok(s.start) && h('span', null, fmtDayLong(s.start)),
          h('span', null, fmtSpan(s.start, s.end)),
          h('span', null, fmtDur(s.durationMin)),
          catChip(s.category), badges(s))),
      h('div', { class: 'small muted sess-sync' },
        ok(s.syncedAt) && h('div', null, 'Synced ' + ago(s.syncedAt)),
        rep.analysisVersion && h('div', null, 'Analysis ' + rep.analysisVersion)));

    /* ---- tiles ---- */
    const hrR = rep.hr || {}, hrv = rep.hrv || {}, st = rep.stress || {}, brR = rep.breathing;
    const tile = (color, label, v, unit, sub, wide) => h('div', { class: 'card tile' + (wide ? ' wide' : '') },
      h('div', { class: 'bar', style: 'background:' + color }),
      h('div', { class: 'l' }, label),
      h('div', { class: 'v' }, v, unit && v !== '—' && h('small', null, unit)),
      sub && h('div', { class: 's' }, sub));
    const hrMin = ok(hrR.min) ? hrR.min : s.minHr, hrMax = ok(hrR.max) ? hrR.max : s.maxHr;
    const breathRec = brR && ok(brR.recordedAvg) ? brR.recordedAvg : s.breathsAvg;
    const tiles = h('div', { class: 'tiles' },
      tile(C.hr, 'Avg heart rate', n0(ok(hrR.avg) ? hrR.avg : s.avgHr), 'bpm',
        ok(hrMin) || ok(hrMax) ? 'Low ' + n0(hrMin) + ' · high ' + n0(hrMax) : null),
      tile(C.rmssd, 'RMSSD', n1(ok(hrv.rmssd) ? hrv.rmssd : s.rmssd), 'ms',
        ['Beat-to-beat variation, higher is calmer',
          hrv.quality ? 'Signal ' + hrv.quality + (ok(hrv.coveragePct) ? ', ' + Math.round(hrv.coveragePct) + '% usable' : '') : null].filter(Boolean).join('. ')),
      tile(C.sdnn, 'SDNN', n1(ok(hrv.sdnn) ? hrv.sdnn : s.sdnn), 'ms',
        ['Overall variation', ok(hrv.ectopic) && hrv.ectopic > 0 ? hrv.ectopic + ' odd beat' + (hrv.ectopic === 1 ? '' : 's') + ' left out' : null,
          ok(hrv.pnn50) ? 'pNN50 ' + hrv.pnn50.toFixed(1) + '%' : null].filter(Boolean).join(' · ')),
      tile(C.stress, 'Stress (avg)', n0(st.avg), 'of 100',
        [ok(st.max) ? 'Peak ' + n0(st.max) : null, ok(st.minutesElevated) ? fmtDur(st.minutesElevated) + ' above 50' : null].filter(Boolean).join(' · ') || null),
      tile(C.breaths, 'Breathing', n1(breathRec), '/min',
        brR && ok(brR.reReadAvg)
          ? h('span', null, 'Recorded live ' + n1(breathRec) + ' · re-read on PC ', h('b', { style: 'color:' + C.breathsReRead }, n1(brR.reReadAvg)),
            ok(brR.reReadCoveragePct) ? ' (' + Math.round(brR.reReadCoveragePct) + '% covered)' : '',
            ok(brR.chestAvg) ? h('span', null, ' · chest motion ', h('b', { style: 'color:' + C.breathsChest }, n1(brR.chestAvg))) : '',
            ok(brR.agreePct) ? ' · live within 3/min of the chest ' + Math.round(brR.agreePct) + '% of the time' : '',
            '. ', brR.note || 'The PC re-reads breathing from the raw heart signal.')
          : 'Recorded live by the phone. No re-read on the PC yet.', true),
      tile(C.text, 'Markers', n0(markers.length || s.markers || 0), null,
        markers.length ? 'Tap one in the list to jump there' + (talk.length ? ' · ' + talk.length + ' lines with Sarah' : '') : 'None added' + (talk.length ? ' · ' + talk.length + ' lines with Sarah' : ''), true));

    /* ---- chart state ---- */
    const t0 = t.length ? t[0] : s.start, t1 = t.length ? t[t.length - 1] : (s.end || s.start);
    const full = [t0, Math.max(t1, t0 + 60000)];
    let medDt = 5000;
    if (t.length > 2) {
      const diffs = [];
      const stepN = Math.max(1, Math.floor(t.length / 200));
      for (let i = stepN; i < t.length; i += stepN) diffs.push((t[i] - t[i - stepN]) / stepN);
      diffs.sort((a, b) => a - b);
      medDt = diffs[diffs.length >> 1] || 5000;
    }
    const S = {
      view: full.slice(), stack: [], cursor: null, pinned: null, sel: null, drag: null, touch: null,
      gap: Math.max(medDt * 6, 20000), charts: [],
    };
    // The raw trace only where the phone marked pressure not usable (elsewhere the usable line is the reading).
    if (Array.isArray(ser.pelvicRaw) && Array.isArray(ser.pelvicExcluded)) ser.pelvicRawExcluded = ser.pelvicRaw.map((v, i) => (ser.pelvicExcluded[i] ? v : null));
    const arr = (k) => (Array.isArray(ser[k]) && ser[k].length === t.length ? ser[k] : null);
    const has = (k) => { const a = arr(k); return !!a && a.some(ok); };

    const defs = [
      { title: 'Heart rate', unit: 'bpm', h: 230, hp: 170, events: true, series: [{ k: 'hr', label: 'Heart rate', color: C.hr, w: 1.8 }] },
      { title: 'Heart rate variability', unit: 'ms', h: 200, hp: 160, legend: true, series: [
        { k: 'rmssd', label: 'RMSSD (beat to beat)', color: C.rmssd }, { k: 'sdnn', label: 'SDNN (overall)', color: C.sdnn }] },
      { title: 'Stress', unit: '0 to 100', h: 180, hp: 150, yLo: 0, yHi: 100, threshold: { v: 50, label: 'Elevated' }, series: [{ k: 'stress', label: 'Stress', color: C.stress }] },
      { title: 'Breathing', unit: 'breaths per minute', h: 180, hp: 150, legend: true, series: [
        { k: 'breaths', label: 'Recorded live', color: C.breaths }, { k: 'breathsReRead', label: 'Re-read on PC', color: C.breathsReRead, dash: true },
        { k: 'breathsChest', label: 'Chest motion (check)', color: C.breathsChest, dash: true }] },
      { title: 'Load', unit: '0–100, body stress score', h: 170, hp: 140, yLo: 0, series: [{ k: 'load', label: 'Load', color: C.load }] },
      // 0.71.1: only usable pressure is plotted as a reading (signed axis: below rest shows); the bucket's low and high
      // keep short squeezes visible; time the phone marked not usable shows its raw trace dashed, with the reason.
      { title: 'Pelvic pressure', unit: pressureUnit(rep.pressure), h: 180, hp: 150, legend: true, excluded: 'pelvicExcluded', series: [
        { k: 'pelvic', label: 'Usable pressure (average)', color: C.pelvic }, { k: 'pelvicMin', label: 'Low', color: C.pelvic, dash: true, w: 0.8 },
        { k: 'pelvicMax', label: 'High', color: C.pelvic, dash: true, w: 0.8 }, { k: 'pelvicRawExcluded', label: 'Raw signal, not usable (for inspection)', color: '#9ca3af', dash: true }] },
    ];
    const chartsEl = h('div', { class: 'charts' });
    defs.forEach((def) => {
      def.series = def.series.filter((sr) => has(sr.k));
      if (!def.series.length) return;
      def.series.forEach((sr) => { sr.a = arr(sr.k); });
      const legend = def.legend && def.series.length > 1
        ? h('div', { class: 'legend' }, def.series.map((sr) => h('span', null, h('i', { class: sr.dash ? 'dash' : '', style: 'border-color:' + sr.color }), sr.label)))
        : null;
      const wrap = h('div', { class: 'canvas-wrap' });
      const cv = h('canvas', { role: 'img', 'aria-label': def.title + ' chart' });
      wrap.append(cv);
      const card = h('section', { class: 'card chart-card' },
        h('div', { class: 'chart-head' }, h('h3', null, def.title, def.unit && h('span', { class: 'u' }, def.unit)), legend), wrap);
      const c = { def, card, wrap, cv, ctx: null, w: 0, hh: 0, L: 50, R: 12, T: 10, B: 26, yr: null };
      S.charts.push(c);
      chartsEl.append(card);
      attachPointer(c);
    });

    /* ---- readout + range tools ---- */
    const readout = h('div', { class: 'readout', 'aria-live': 'off' });
    const markerBox = h('div', { class: 'marker-box', style: 'display:none' });
    const tools = h('div', { class: 'chart-tools' }, readout, markerBox);
    const rangeRow = h('div', { class: 'range-row' });
    const span = full[1] - full[0];
    const RANGES = [[null, 'All'], [2 * 3600e3, '2 h'], [30 * 60e3, '30 min'], [10 * 60e3, '10 min']].filter((r) => r[0] == null || r[0] < span * 0.95);

    function viewSpan() { return S.view[1] - S.view[0]; }
    function clampView(a, b) {
      const w = Math.min(b - a, span);
      if (a < full[0]) { a = full[0]; b = a + w; }
      if (b > full[1]) { b = full[1]; a = b - w; }
      return [a, b];
    }
    function setView(a, b, push) {
      if (push) S.stack.push(S.view.slice());
      S.view = clampView(a, b);
      drawRange();
      schedule();
    }
    function centerOn() {
      if (S.pinned != null) return S.pinned;
      if (S.sel != null) return markers[S.sel].t;
      if (viewSpan() < span * 0.98) return (S.view[0] + S.view[1]) / 2;
      return null;
    }
    function drawRange() {
      const vs = viewSpan();
      const zoomed = vs < span * 0.98;
      const btns = RANGES.map(([ms, label]) => {
        const on = ms == null ? !zoomed : Math.abs(vs - ms) < 2000;
        return h('button', {
          class: 'btn' + (on ? ' on' : ''), 'aria-pressed': String(on),
          onclick: () => {
            if (ms == null) { S.stack = []; setView(full[0], full[1], false); return; }
            const c = centerOn();
            const a = c == null ? full[0] : c - ms / 2;
            setView(a, a + ms, true);
          },
        }, label);
      });
      const pan = (dir) => { const w = viewSpan(); setView(S.view[0] + dir * w * 0.75, S.view[1] + dir * w * 0.75, false); };
      rc(rangeRow, ...btns,
        zoomed && h('span', { class: 'sep' }),
        zoomed && h('button', { class: 'btn', title: 'Earlier', 'aria-label': 'Show earlier', disabled: S.view[0] <= full[0] + 500, onclick: () => pan(-1) }, '‹ Earlier'),
        zoomed && h('button', { class: 'btn', title: 'Later', 'aria-label': 'Show later', disabled: S.view[1] >= full[1] - 500, onclick: () => pan(1) }, 'Later ›'),
        S.stack.length > 0 && h('button', { class: 'btn', onclick: () => { const v = S.stack.pop(); S.view = clampView(v[0], v[1]); drawRange(); schedule(); } }, '↩ Back'),
        h('span', { class: 'info' }, zoomed ? 'Showing ' + fmtSpan(S.view[0], S.view[1]) + ' (' + fmtSpanMs(vs) + ')' : (window.matchMedia('(pointer: fine)').matches ? 'Drag across a chart to zoom in' : '')));
    }

    const valueAt = (a, tc) => {
      if (!a) return null;
      const i = nearestIdx(t, tc);
      if (i < 0 || Math.abs(t[i] - tc) > S.gap) return null;
      return a[i];
    };
    function updateReadout() {
      const tc = S.cursor;
      if (tc == null) {
        rc(readout, h('span', { class: 'hint' }, isPhone()
          ? 'Tap or slide along a chart to read the numbers.'
          : 'Move over a chart to read the numbers. Click a marker line to select it.'));
        return;
      }
      const item = (k, v, color) => h('span', { class: 'ri' }, h('span', { class: 'k' }, k), h('b', { style: color ? 'color:' + color : '' }, v));
      const items = [h('span', { class: 'rt' }, fmtTime(tc, viewSpan() <= 15 * 60e3))];
      items.push(item('HR', n0(valueAt(arr('hr'), tc)), C.hr));
      items.push(item('RMSSD', n1(valueAt(arr('rmssd'), tc)), C.rmssd));
      items.push(item('SDNN', n1(valueAt(arr('sdnn'), tc)), C.sdnn));
      items.push(item('Stress', n0(valueAt(arr('stress'), tc)), C.stress));
      items.push(item('Breathing', n1(valueAt(arr('breaths'), tc)), C.breaths));
      if (has('breathsReRead')) items.push(item('Re-read', n1(valueAt(arr('breathsReRead'), tc)), C.breathsReRead));
      if (has('breathsChest')) items.push(item('Chest', n1(valueAt(arr('breathsChest'), tc)), C.breathsChest));
      if (has('load')) items.push(item('Load', n0(valueAt(arr('load'), tc)), C.load));
      if (has('pelvic')) items.push(item('Pelvic', n1(valueAt(arr('pelvic'), tc)), C.pelvic));
      rc(readout, ...items);
    }
    function updateMarkerBox() {
      if (S.sel == null) { markerBox.style.display = 'none'; return; }
      const m = markers[S.sel];
      markerBox.style.display = '';
      rc(markerBox, 
        h('b', { class: 'nowrap' }, fmtTime(m.t)),
        h('span', { class: 'chip mk' }, m.label || (m.types || []).join(', ') || 'Marker'),
        h('span', { style: 'min-width:0' }, m.note || ''),
        h('button', { class: 'btn x', style: 'min-height:32px;padding:0 12px', 'aria-label': 'Clear selected marker', onclick: () => selectMarker(null) }, '✕'));
    }

    /* ---- drawing ---- */
    let raf = 0;
    function schedule() { if (!raf) raf = requestAnimationFrame(() => { raf = 0; S.charts.forEach(drawChart); }); }
    function sizeAll() {
      const phone = isPhone();
      S.charts.forEach((c) => {
        const w = Math.floor(c.wrap.clientWidth);
        if (!w) return;
        c.w = w; c.hh = phone ? c.def.hp : c.def.h;
        c.L = phone ? 40 : 50;
        c.ctx = fitCanvas(c.cv, w, c.hh);
      });
      S.charts.forEach(drawChart);
    }
    const X = (c, tt) => c.L + (tt - S.view[0]) / (S.view[1] - S.view[0]) * (c.w - c.L - c.R);
    const T = (c, x) => S.view[0] + (x - c.L) / (c.w - c.L - c.R) * (S.view[1] - S.view[0]);

    function timeTicks(c) {
      const vs = viewSpan();
      const pw = c.w - c.L - c.R;
      const steps = [5e3, 10e3, 15e3, 30e3, 60e3, 120e3, 300e3, 600e3, 900e3, 1800e3, 3600e3, 7200e3, 10800e3, 21600e3, 43200e3, 86400e3];
      let step = steps[steps.length - 1];
      for (const st of steps) {
        const minPx = st < 60e3 ? 110 : 84;
        if (pw * st / vs >= minPx) { step = st; break; }
      }
      const base = new Date(S.view[0]); base.setHours(0, 0, 0, 0);
      const b = base.getTime();
      const out = [];
      for (let x = b + Math.ceil((S.view[0] - b) / step) * step; x <= S.view[1]; x += step) out.push(x);
      return { ticks: out, secs: step < 60e3 };
    }

    function drawLine(ctx, c, a, i0, i1, color, width, dash) {
      ctx.strokeStyle = color;
      ctx.lineWidth = width || 1.6;
      ctx.setLineDash(dash ? [6, 4] : []);
      ctx.lineJoin = 'round';
      ctx.lineCap = 'round';
      const lo = c.yr.lo, hi = c.yr.hi, top = c.T, ph = c.hh - c.T - c.B;
      const Y = (v) => top + (1 - (v - lo) / (hi - lo)) * ph;
      ctx.beginPath();
      let pen = false, prevT = null, b = null, segN = 0, lone = [];
      const emit = (p) => { if (!pen) { ctx.moveTo(p.x, p.y); pen = true; } else ctx.lineTo(p.x, p.y); segN++; };
      const flush = () => {
        if (!b) return;
        const pts = [b.f, b.mn, b.mx, b.l].sort((p, q) => p.i - q.i);
        let last = -1;
        for (const p of pts) { if (p.i !== last) { emit(p); last = p.i; } }
        b = null;
      };
      const endSeg = () => { flush(); if (pen && segN === 1 && lastPt) lone.push(lastPt); pen = false; segN = 0; };
      let lastPt = null;
      for (let i = i0; i <= i1; i++) {
        const v = a[i];
        if (!ok(v)) { endSeg(); prevT = null; continue; }
        if (prevT != null && t[i] - prevT > S.gap) endSeg();
        prevT = t[i];
        const x = X(c, t[i]), y = Y(v), col = Math.floor(x);
        lastPt = { x, y };
        if (b && col !== b.c) flush();
        if (!b) { const p = { x, y, i }; b = { c: col, f: p, mn: p, mx: p, l: p }; }
        else { const p = { x, y, i }; if (y < b.mn.y) b.mn = p; if (y > b.mx.y) b.mx = p; b.l = p; }
      }
      endSeg();
      ctx.stroke();
      ctx.setLineDash([]);
      if (lone.length) {
        ctx.fillStyle = color;
        lone.forEach((p) => { ctx.beginPath(); ctx.arc(p.x, p.y, 1.8, 0, Math.PI * 2); ctx.fill(); });
      }
    }

    function drawChart(c) {
      const ctx = c.ctx;
      if (!ctx || !c.w) return;
      const W = c.w, H = c.hh, L = c.L, R = c.R, Tp = c.T, B = c.B;
      const pw = W - L - R, ph = H - Tp - B;
      ctx.clearRect(0, 0, W, H);
      ctx.font = FONT;
      if (!t.length) return;
      const i0 = Math.max(0, lowerBound(t, S.view[0]) - 1);
      const i1 = Math.min(t.length - 1, lowerBound(t, S.view[1]) + 1);
      let lo = Infinity, hi = -Infinity;
      c.def.series.forEach((sr) => {
        for (let i = i0; i <= i1; i++) { const v = sr.a[i]; if (ok(v)) { if (v < lo) lo = v; if (v > hi) hi = v; } }
      });
      const anyData = lo <= hi;
      if (c.def.threshold && anyData) { hi = Math.max(hi, c.def.threshold.v); }
      if (ok(c.def.yHi) && anyData) hi = Math.max(hi, c.def.yHi * 0.5);
      c.yr = niceRange(anyData ? lo : 0, anyData ? hi : 1, Math.max(3, Math.floor(ph / 42)), c.def.yLo, c.def.yHi);
      const Y = (v) => Tp + (1 - (v - c.yr.lo) / (c.yr.hi - c.yr.lo)) * ph;

      // grid + y labels
      ctx.textBaseline = 'middle';
      ctx.textAlign = 'right';
      const dec = c.yr.step < 1 ? 1 : 0;
      for (let v = c.yr.lo; v <= c.yr.hi + c.yr.step * 1e-6; v += c.yr.step) {
        const y = Math.round(Y(v)) + 0.5;
        ctx.strokeStyle = C.grid; ctx.lineWidth = 1;
        ctx.beginPath(); ctx.moveTo(L, y); ctx.lineTo(W - R, y); ctx.stroke();
        ctx.fillStyle = C.muted;
        ctx.fillText(v.toFixed(dec), L - 8, y);
      }
      // time ticks
      const tk = timeTicks(c);
      ctx.textAlign = 'center';
      ctx.textBaseline = 'alphabetic';
      tk.ticks.forEach((tt) => {
        const x = Math.round(X(c, tt)) + 0.5;
        ctx.strokeStyle = 'rgba(28,39,49,0.7)';
        ctx.beginPath(); ctx.moveTo(x, Tp); ctx.lineTo(x, Tp + ph); ctx.stroke();
        const label = fmtTime(tt, tk.secs);
        const lw = ctx.measureText(label).width;
        if (x - lw / 2 < 2 || x + lw / 2 > W - 2) return;
        ctx.fillStyle = C.muted;
        ctx.fillText(label, x, H - 7);
      });

      ctx.save();
      ctx.beginPath(); ctx.rect(L, Tp - 2, pw, ph + 4); ctx.clip();

      // marker spans + pins
      markers.forEach((m, mi) => {
        if (ok(m.end) && m.end > m.t && m.end >= S.view[0] && m.t <= S.view[1]) {
          const xa = X(c, m.t), xb = X(c, m.end);
          ctx.fillStyle = mi === S.sel ? 'rgba(230,237,243,0.09)' : 'rgba(230,237,243,0.04)';
          ctx.fillRect(xa, Tp, xb - xa, ph);
        }
      });
      // 0.71.1: time the phone marked not usable (pressure): shaded, so a dashed raw trace never reads as a reading.
      const exc = c.def.excluded && Array.isArray(ser[c.def.excluded]) ? ser[c.def.excluded] : null;
      if (exc) {
        ctx.fillStyle = 'rgba(156,163,175,0.12)';
        for (let i = i0; i <= i1; i++) if (exc[i]) { const xa = X(c, t[i]), xb = X(c, t[Math.min(i + 1, t.length - 1)] || t[i]); ctx.fillRect(xa, Tp, Math.max(1, xb - xa), ph); }
      }
      // threshold
      if (c.def.threshold) {
        const y = Math.round(Y(c.def.threshold.v)) + 0.5;
        ctx.strokeStyle = hexA(C.stress, 0.7); ctx.lineWidth = 1.2; ctx.setLineDash([6, 5]);
        ctx.beginPath(); ctx.moveTo(L, y); ctx.lineTo(W - R, y); ctx.stroke(); ctx.setLineDash([]);
      }
      // series
      if (anyData) c.def.series.forEach((sr) => drawLine(ctx, c, sr.a, i0, i1, sr.dash ? hexA(sr.color, 0.9) : sr.color, sr.w || (sr.dash ? 1.6 : 1.7), sr.dash));
      if (c.def.threshold) {
        const y = Math.round(Y(c.def.threshold.v)) + 0.5;
        const label = c.def.threshold.label + ' (' + c.def.threshold.v + ')';
        const tw = ctx.measureText(label).width;
        ctx.fillStyle = 'rgba(12,18,24,0.85)';
        ctx.fillRect(L + 4, y - 19, tw + 10, 17);
        ctx.fillStyle = hexA(C.stress, 1); ctx.textAlign = 'left'; ctx.textBaseline = 'bottom';
        ctx.fillText(label, L + 9, y - 4);
      }
      // marker lines on top of series
      markers.forEach((m, mi) => {
        if (m.t < S.view[0] || m.t > S.view[1]) return;
        const x = Math.round(X(c, m.t)) + 0.5;
        const sel = mi === S.sel;
        ctx.strokeStyle = sel ? 'rgba(230,237,243,0.95)' : 'rgba(230,237,243,0.32)';
        ctx.lineWidth = sel ? 2 : 1;
        ctx.beginPath(); ctx.moveTo(x, Tp); ctx.lineTo(x, Tp + ph); ctx.stroke();
        ctx.fillStyle = sel ? C.text : 'rgba(230,237,243,0.6)';
        ctx.beginPath(); ctx.moveTo(x - 5, Tp); ctx.lineTo(x + 5, Tp); ctx.lineTo(x, Tp + 7); ctx.closePath(); ctx.fill();
      });
      // sensor dropouts
      if (c.def.events) {
        events.forEach((ev) => {
          if (ev.t < S.view[0] || ev.t > S.view[1]) return;
          const bad = /disconnect|lost|drop|error/i.test(ev.kind || '');
          const x = X(c, ev.t);
          ctx.fillStyle = bad ? C.bp : C.hr;
          ctx.beginPath(); ctx.moveTo(x - 5, Tp + ph); ctx.lineTo(x + 5, Tp + ph); ctx.lineTo(x, Tp + ph - 8); ctx.closePath(); ctx.fill();
        });
      }
      ctx.restore();

      if (!anyData) {
        ctx.fillStyle = C.muted; ctx.textAlign = 'center'; ctx.textBaseline = 'middle';
        ctx.fillText('No readings in this stretch', L + pw / 2, Tp + ph / 2);
      }
      // drag selection
      if (S.drag && S.drag.moved) {
        const a = Math.max(L, Math.min(S.drag.x0, S.drag.x1)), b = Math.min(W - R, Math.max(S.drag.x0, S.drag.x1));
        ctx.fillStyle = 'rgba(79,195,247,0.14)'; ctx.fillRect(a, Tp, b - a, ph);
        ctx.strokeStyle = 'rgba(79,195,247,0.7)'; ctx.lineWidth = 1;
        ctx.strokeRect(a + 0.5, Tp + 0.5, b - a - 1, ph - 1);
      }
      // cursor
      if (S.cursor != null && S.cursor >= S.view[0] && S.cursor <= S.view[1]) {
        const x = Math.round(X(c, S.cursor)) + 0.5;
        ctx.strokeStyle = 'rgba(230,237,243,0.75)'; ctx.lineWidth = 1;
        ctx.beginPath(); ctx.moveTo(x, Tp); ctx.lineTo(x, Tp + ph); ctx.stroke();
        c.def.series.forEach((sr) => {
          const v = valueAt(sr.a, S.cursor);
          if (!ok(v)) return;
          const y = Y(v);
          if (y < Tp - 1 || y > Tp + ph + 1) return;
          ctx.fillStyle = sr.color; ctx.strokeStyle = C.bg; ctx.lineWidth = 2;
          ctx.beginPath(); ctx.arc(x, y, 4.5, 0, Math.PI * 2); ctx.fill(); ctx.stroke();
        });
      }
    }

    /* ---- interaction ---- */
    const markerEls = [];
    function selectMarker(i, opts) {
      S.sel = i;
      markerEls.forEach((el, k) => el.classList.toggle('sel', k === i));
      if (i != null) {
        const m = markers[i];
        S.pinned = S.cursor = m.t;
        ensureVisible(m.t);
        if (opts && opts.fromChart && !isNarrow() && markerEls[i]) {
          const list = markerEls[i].parentElement;
          const top = markerEls[i].offsetTop;
          if (top < list.scrollTop || top > list.scrollTop + list.clientHeight - 60) list.scrollTo({ top: Math.max(0, top - list.clientHeight / 3), behavior: 'smooth' });
        }
      }
      updateMarkerBox();
      updateReadout();
      schedule();
    }
    function ensureVisible(tt) {
      if (tt < S.view[0] || tt > S.view[1]) {
        const w = viewSpan();
        S.view = clampView(tt - w / 2, tt + w / 2);
        drawRange();
      }
    }
    function jumpTo(tt) {
      S.pinned = S.cursor = tt;
      ensureVisible(tt);
      updateReadout();
      schedule();
      if (isNarrow()) {
        const y = rangeRow.getBoundingClientRect().top + window.scrollY - 8;
        window.scrollTo({ top: y, behavior: 'smooth' });
      }
    }
    function hitMarker(c, x, tol) {
      let best = null, bd = tol;
      markers.forEach((m, i) => {
        if (m.t < S.view[0] || m.t > S.view[1]) return;
        const d = Math.abs(X(c, m.t) - x);
        if (d <= bd) { bd = d; best = i; }
      });
      return best;
    }
    function attachPointer(c) {
      const cv = c.cv;
      const lx = (e) => e.clientX - cv.getBoundingClientRect().left;
      const clampT = (x) => Math.max(S.view[0], Math.min(S.view[1], T(c, x)));
      const setCursor = (x) => { S.cursor = clampT(x); updateReadout(); schedule(); };
      const tapAt = (x, tol) => {
        const mi = hitMarker(c, x, tol);
        if (mi != null) { selectMarker(mi, { fromChart: true }); return; }
        S.pinned = S.cursor = clampT(x);
        if (S.sel != null) selectMarker(null); else { updateReadout(); schedule(); }
      };
      cv.addEventListener('pointerdown', (e) => {
        const x = lx(e);
        if (e.pointerType === 'mouse') {
          if (e.button !== 0) return;
          S.drag = { x0: x, x1: x, moved: false, c };
          try { cv.setPointerCapture(e.pointerId); } catch (err) { /* ignore */ }
          e.preventDefault();
        } else {
          S.touch = { x0: x, moved: false };
          setCursor(x);
        }
      });
      cv.addEventListener('pointermove', (e) => {
        const x = lx(e);
        if (e.pointerType === 'mouse') {
          setCursor(x);
          if (S.drag && S.drag.c === c) {
            S.drag.x1 = x;
            if (Math.abs(x - S.drag.x0) > 5) S.drag.moved = true;
          }
        } else if (S.touch) {
          if (Math.abs(x - S.touch.x0) > 8) S.touch.moved = true;
          setCursor(x);
          S.pinned = S.cursor;
        }
      });
      cv.addEventListener('pointerup', (e) => {
        const x = lx(e);
        if (e.pointerType === 'mouse') {
          const d = S.drag;
          S.drag = null;
          if (d && d.moved && Math.abs(d.x1 - d.x0) > 8) {
            let a = T(c, Math.min(d.x0, d.x1)), b = T(c, Math.max(d.x0, d.x1));
            if (b - a < 60e3) { const m = (a + b) / 2; a = m - 30e3; b = m + 30e3; }
            setView(a, b, true);
          } else tapAt(x, 7);
          schedule();
        } else if (S.touch) {
          if (!S.touch.moved) tapAt(x, 16);
          S.touch = null;
        }
      });
      cv.addEventListener('pointercancel', () => { S.drag = null; S.touch = null; schedule(); });
      cv.addEventListener('pointerleave', (e) => {
        if (e.pointerType === 'mouse' && !S.drag) { S.cursor = S.pinned; updateReadout(); schedule(); }
      });
    }

    /* ---- side lists ---- */
    const mkList = h('div', { class: 'list' });
    if (!markers.length) mkList.append(h('div', { class: 'msg' }, 'No markers or notes in this session.'));
    markers.forEach((m, i) => {
      const extra = [];
      if (ok(m.wellbeing)) extra.push('Wellbeing ' + m.wellbeing);
      if (ok(m.selfStress)) extra.push('My stress ' + m.selfStress);
      if (ok(m.end) && m.end > m.t) extra.push('Lasted ' + fmtSpanMs(m.end - m.t));
      const el = h('div', {
        class: 'mk-item', role: 'button', tabindex: '0',
        onclick: () => { selectMarker(i); jumpTo(m.t); },
        onkeydown: (e) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); selectMarker(i); jumpTo(m.t); } },
      },
      h('div', { class: 'mk-time' }, fmtTime(m.t)),
      h('div', { class: 'mk-body' },
        h('span', { class: 'chip mk' }, m.label || (m.types || []).join(', ') || 'Marker'),
        m.note && h('div', { class: 'mk-note' }, m.note),
        extra.length > 0 && h('div', { class: 'mk-extra' }, extra.join(' · '))));
      markerEls.push(el);
      mkList.append(el);
    });
    const talkList = h('div', { class: 'list talk' });
    if (!talk.length) talkList.append(h('div', { class: 'msg' }, 'No conversation with Sarah during this session.'));
    talk.forEach((x) => {
      const sarah = String(x.who).toLowerCase() === 'sarah';
      talkList.append(h('div', {
        class: 'talk-item ' + (sarah ? 'sarah' : 'ben'), role: 'button', tabindex: '0',
        title: 'Jump the charts to ' + fmtTime(x.t),
        onclick: () => jumpTo(x.t),
        onkeydown: (e) => { if (e.key === 'Enter') jumpTo(x.t); },
      }, h('div', { class: 'who' }, h('span', null, sarah ? 'Sarah' : 'Ben'), h('span', { class: 'tm' }, fmtTime(x.t))), x.text));
    });

    const sideCards = [];
    if (s.notes && String(s.notes).trim()) {
      sideCards.push(h('section', { class: 'card notes-card' }, h('div', { class: 'card-head' }, h('h2', null, 'Session notes')), h('p', null, s.notes)));
    }
    sideCards.push(h('section', { class: 'card' },
      h('div', { class: 'card-head' }, h('h2', null, 'Notes and markers'), h('span', { class: 'small muted' }, markers.length ? markers.length + ' · tap to jump' : '')), mkList));
    sideCards.push(h('section', { class: 'card' },
      h('div', { class: 'card-head' }, h('h2', null, 'Talking with Sarah'), h('span', { class: 'small muted' }, talk.length ? talk.length + ' lines' : '')), talkList));

    // extra details (collapsed)
    const moreBits = [];
    if (events.length) {
      moreBits.push(h('h3', { style: 'margin:4px 0 6px' }, 'Sensor events'),
        h('div', null, events.map((ev) => h('div', { class: 'ev' + (/disconnect|lost|drop|error/i.test(ev.kind || '') ? ' bad' : '') },
          h('span', { class: 'tm' }, fmtTime(ev.t, true)),
          h('span', { class: 'what' }, humanKey(ev.device || 'sensor') + ' ' + String(ev.kind || '').toLowerCase() + (ev.detail ? ': ' + ev.detail : ''))))));
    }
    const kv = [['Session ID', s.id], ['Revision', s.revision], ['Synced', ok(s.syncedAt) ? fmtDay(s.syncedAt) + ' ' + fmtTime(s.syncedAt) : null],
      ['Analysis version', rep.analysisVersion], ['Chart points', t.length || null]];
    if (s.details && typeof s.details === 'object' && !Array.isArray(s.details)) {
      Object.keys(s.details).forEach((k) => {
        const v = s.details[k];
        kv.push([humanKey(k), v != null && typeof v === 'object' ? JSON.stringify(v).replace(/[{}"]/g, '').replace(/,/g, ', ').replace(/:/g, ': ') : v]);
      });
    }
    moreBits.push(h('h3', { style: 'margin:12px 0 6px' }, 'Details'),
      h('dl', { class: 'kv' }, kv.filter((p) => p[1] != null && p[1] !== '').map((p) => [h('dt', null, p[0]), h('dd', null, String(p[1]))])));
    if (s.details != null && (typeof s.details !== 'object' || Array.isArray(s.details))) moreBits.push(h('pre', { class: 'json' }, JSON.stringify(s.details, null, 2)));
    sideCards.push(h('section', { class: 'card' }, h('details', { class: 'more' },
      h('summary', null, 'More about this session' + (events.length ? ' · ' + events.length + ' sensor event' + (events.length === 1 ? '' : 's') : '')), moreBits)));

    const main = h('div', { class: 'sess-main' }, rangeRow, tools,
      S.charts.length ? chartsEl : h('div', { class: 'card msg' }, 'No chart data was stored for this session.'));
    const side = h('aside', { class: 'side' }, sideCards);
    rc($app, back, head, tiles, h('div', { class: 'sess-layout' }, main, side));

    drawRange();
    updateReadout();
    sizeAll();
    const ro = new ResizeObserver(() => sizeAll());
    ro.observe(chartsEl);
    const onResize = () => sizeAll();
    window.addEventListener('resize', onResize);
    const onKey = (e) => {
      if (e.key === 'Escape') { if (S.sel != null) selectMarker(null); else if (S.stack.length) { const v = S.stack.pop(); S.view = clampView(v[0], v[1]); drawRange(); schedule(); } }
    };
    document.addEventListener('keydown', onKey);
    onCleanup(() => { ro.disconnect(); window.removeEventListener('resize', onResize); document.removeEventListener('keydown', onKey); if (raf) cancelAnimationFrame(raf); });
  }

  /* ================================================================== TRENDS */
  let trendRange = localStorage.getItem('trendRange') || '90';

  function trendChart(cfg) {
    // cfg: {title, unit, color?, series:[{label,color,pts:[{t,v,raw}],dash}], fmt(v), pickText(pt, sr), latestText(ptsBySeries), yLo, yHi, open(pt)}
    const now = h('div', { class: 'now' });
    const wrap = h('div', { class: 'canvas-wrap' });
    const cv = h('canvas', { role: 'img', 'aria-label': cfg.title + ' chart' });
    wrap.append(cv);
    const empty = h('div', { class: 'empty-chart', style: 'display:none' }, 'No readings in this range.');
    const legend = h('div', { class: 'legend' });
    function drawLegend() {
      if (cfg.byCat) {
        const cats = [];
        st.vis.forEach((arr) => arr.forEach((p) => { const c = p.raw && p.raw.category || 'Uncategorized'; if (!cats.includes(c)) cats.push(c); }));
        rc(legend, cats.length > 1 ? cats.map((c) => h('span', null, h('i', { class: 'dot', style: 'background:' + catColor(c) }), c)) : null);
      } else if (cfg.series.length > 1) {
        rc(legend, cfg.series.map((sr) => h('span', null, h('i', { class: 'dot', style: 'background:' + sr.color }), sr.label)));
      }
    }
    const card = h('section', { class: 'card trend-card' },
      h('div', { class: 'chart-head' }, h('h3', null, cfg.title, cfg.unit && h('span', { class: 'u' }, cfg.unit)), legend),
      now, wrap, empty);
    const st = { x0: 0, x1: 1, w: 0, hh: 0, ctx: null, pick: null, vis: [], L: 50, R: 14, T: 12, B: 26, yr: null };

    function visible() { return cfg.series.map((sr) => sr.pts.filter((p) => p.t >= st.x0 && p.t <= st.x1 && ok(p.v))); }
    function setRange(a, b) { st.x0 = a; st.x1 = b; st.pick = null; }
    function resize() {
      const w = Math.floor(wrap.clientWidth);
      if (!w) return;
      st.w = w; st.hh = isPhone() ? 170 : 220; st.L = isPhone() ? 40 : 50;
      st.ctx = fitCanvas(cv, w, st.hh);
      draw();
    }
    const X = (tt) => st.L + (tt - st.x0) / (st.x1 - st.x0) * (st.w - st.L - st.R);
    function setNow() {
      if (st.pick) {
        const sr = cfg.series[st.pick.s];
        rc(now, ...[].concat(cfg.pickText(st.pick.p, sr)),
          cfg.open && st.pick.p.raw && st.pick.p.raw.id ? h('a', { class: 'btn', href: '#/session/' + encodeURIComponent(st.pick.p.raw.id) }, 'Open session ›') : null);
      } else {
        const vis = st.vis;
        const anyPts = vis.some((v) => v.length);
        rc(now, ...(anyPts ? [].concat(cfg.latestText(vis)) : []));
      }
    }
    function draw() {
      st.vis = visible();
      drawLegend();
      const anyPts = st.vis.some((v) => v.length);
      wrap.style.display = anyPts ? '' : 'none';
      empty.style.display = anyPts ? 'none' : '';
      setNow();
      const ctx = st.ctx;
      if (!anyPts || !ctx || !st.w) return;
      const W = st.w, H = st.hh, L = st.L, R = st.R, Tp = st.T, B = st.B, pw = W - L - R, ph = H - Tp - B;
      ctx.clearRect(0, 0, W, H);
      ctx.font = FONT;
      let lo = Infinity, hi = -Infinity;
      st.vis.forEach((arr) => arr.forEach((p) => { if (p.v < lo) lo = p.v; if (p.v > hi) hi = p.v; }));
      if (ok(cfg.yHi)) hi = Math.min(hi, cfg.yHi);
      st.yr = niceRange(lo, hi, Math.max(3, Math.floor(ph / 44)), cfg.yLo);
      if (ok(cfg.yHi) && st.yr.hi > cfg.yHi) st.yr.hi = Math.max(cfg.yHi, hi);
      const Y = (v) => Tp + (1 - (v - st.yr.lo) / (st.yr.hi - st.yr.lo)) * ph;
      ctx.textAlign = 'right'; ctx.textBaseline = 'middle';
      const dec = st.yr.step < 1 ? 1 : 0;
      for (let v = st.yr.lo; v <= st.yr.hi + st.yr.step * 1e-6; v += st.yr.step) {
        const y = Math.round(Y(v)) + 0.5;
        ctx.strokeStyle = C.grid; ctx.lineWidth = 1;
        ctx.beginPath(); ctx.moveTo(L, y); ctx.lineTo(W - R, y); ctx.stroke();
        ctx.fillStyle = C.muted; ctx.fillText(v.toFixed(dec), L - 8, y);
      }
      // date ticks
      const day = 86400e3, span = st.x1 - st.x0;
      const steps = [1, 2, 3, 7, 14, 30, 61, 91, 182, 365];
      let sd = steps[steps.length - 1];
      for (const s of steps) { if (pw * s * day / span >= 70) { sd = s; break; } }
      const base = new Date(st.x0); base.setHours(0, 0, 0, 0);
      ctx.textAlign = 'center'; ctx.textBaseline = 'alphabetic';
      const ticks = [];
      if (sd >= 30) {
        const m = new Date(base); m.setDate(1);
        const months = Math.round(sd / 30.4);
        while (m.getTime() <= st.x1) { if (m.getTime() >= st.x0) ticks.push(m.getTime()); m.setMonth(m.getMonth() + months); }
      } else if (sd === 7 || sd === 14) {
        const m = new Date(base); m.setDate(m.getDate() - m.getDay()); // align to Sundays
        while (m.getTime() <= st.x1) { if (m.getTime() >= st.x0) ticks.push(m.getTime()); m.setDate(m.getDate() + sd); }
      } else {
        const m = new Date(base);
        while (m.getTime() <= st.x1) { if (m.getTime() >= st.x0) ticks.push(m.getTime()); m.setDate(m.getDate() + sd); }
      }
      ticks.forEach((tt) => {
        const x = Math.round(X(tt)) + 0.5;
        ctx.strokeStyle = 'rgba(28,39,49,0.7)';
        ctx.beginPath(); ctx.moveTo(x, Tp); ctx.lineTo(x, Tp + ph); ctx.stroke();
        const label = sd >= 30 ? new Date(tt).toLocaleDateString('en-US', { month: 'short', year: sameYear(tt) ? undefined : '2-digit' }) : fmtDate(tt);
        const lw = ctx.measureText(label).width;
        if (x - lw / 2 < 2 || x + lw / 2 > W - 2) return;
        ctx.fillStyle = C.muted; ctx.fillText(label, x, H - 7);
      });
      // series
      const r = isPhone() ? 3.2 : 3.6;
      cfg.series.forEach((sr, si) => {
        const pts = st.vis[si];
        ctx.strokeStyle = cfg.byCat ? 'rgba(139,154,167,0.3)' : hexA(sr.color, 0.45); ctx.lineWidth = 1.2; ctx.setLineDash([]);
        ctx.beginPath();
        pts.forEach((p, i) => { const x = X(p.t), y = Y(p.v); if (i) ctx.lineTo(x, y); else ctx.moveTo(x, y); });
        ctx.stroke();
        pts.forEach((p) => {
          ctx.fillStyle = cfg.byCat ? catColor(p.raw && p.raw.category) : sr.color;
          ctx.beginPath(); ctx.arc(X(p.t), Y(p.v), r, 0, Math.PI * 2); ctx.fill();
        });
      });
      if (st.pick) {
        const p = st.pick.p, x = X(p.t), y = Y(p.v);
        ctx.strokeStyle = 'rgba(230,237,243,0.35)'; ctx.lineWidth = 1;
        ctx.beginPath(); ctx.moveTo(Math.round(x) + 0.5, Tp); ctx.lineTo(Math.round(x) + 0.5, Tp + ph); ctx.stroke();
        ctx.strokeStyle = C.text; ctx.lineWidth = 2;
        ctx.beginPath(); ctx.arc(x, y, r + 3.5, 0, Math.PI * 2); ctx.stroke();
      }
    }
    function pickAt(x, tol) {
      let best = null, bd = tol;
      st.vis.forEach((arr, si) => arr.forEach((p) => { const d = Math.abs(X(p.t) - x); if (d < bd) { bd = d; best = { s: si, p }; } }));
      return best;
    }
    const lx = (e) => e.clientX - cv.getBoundingClientRect().left;
    let down = null;
    cv.addEventListener('pointermove', (e) => {
      if (e.pointerType === 'mouse') { st.pick = pickAt(lx(e), 30); draw(); }
      else if (down && Math.abs(lx(e) - down) > 8) { st.pick = pickAt(lx(e), 30); draw(); }
    });
    cv.addEventListener('pointerdown', (e) => { down = lx(e); });
    cv.addEventListener('pointerup', (e) => {
      if (e.pointerType !== 'mouse') { st.pick = pickAt(lx(e), 30); draw(); }
      else if (cfg.open && st.pick && st.pick.p.raw && st.pick.p.raw.id) location.hash = '#/session/' + encodeURIComponent(st.pick.p.raw.id);
      down = null;
    });
    cv.addEventListener('pointerleave', (e) => { if (e.pointerType === 'mouse') { st.pick = null; draw(); } });
    if (cfg.open) cv.style.cursor = 'pointer';
    return { card, draw, resize, setRange };
  }

  async function viewTrends(alive) {
    document.title = 'Trends · Sarah home base';
    const chips = h('div', { class: 'btn-row', role: 'toolbar', 'aria-label': 'Time range' });
    const head = h('div', { class: 'page-head' },
      h('div', null, h('h1', null, 'Trends'), h('div', { class: 'sub' }, 'How things change across sessions and health readings')), chips);
    rc($app, head, loadingEl('Loading trends…'));
    let d;
    try { d = await api('/api/trends'); } catch (e) {
      if (alive()) rc($app, head, errorEl(e, route));
      return;
    }
    if (!alive()) return;
    const ses = (d.sessions || []).filter((x) => x && ok(x.start)).sort((a, b) => a.start - b.start);
    // 0.71.1: samples are left out on the server; say how many sessions these charts use, and how many samples weren't.
    if (ok(d.eligibleSessions)) head.querySelector('.sub').textContent = 'How things change across ' + d.eligibleSessions + ' of your sessions and your health readings' + (d.samplesExcluded ? ' · ' + d.samplesExcluded + ' sample session' + (d.samplesExcluded === 1 ? '' : 's') + ' left out' : '');
    const P = (arr, tk, vk) => (arr || []).filter((x) => x && ok(x[tk]) && ok(x[vk])).map((x) => ({ t: x[tk], v: x[vk], raw: x })).sort((a, b) => a.t - b.t);
    const bp = (d.bp || []).filter((x) => x && ok(x.t));
    const avg = (pts) => pts.length ? pts.reduce((a, p) => a + p.v, 0) / pts.length : null;
    const sessPick = (unit, fmt) => (p) => [h('b', null, fmt(p.v)), ' ' + unit + ' · ' + fmtDay(p.t) + ' · ' + [p.raw.category, ok(p.raw.durationMin) ? fmtDur(p.raw.durationMin) : null].filter(Boolean).join(', ') + ' '];
    const sessLatest = (unit, fmt) => (vis) => {
      const pts = vis[0], last = pts[pts.length - 1];
      if (!last) return [];
      return [h('b', null, fmt(last.v)), ' ' + unit + ' last session (' + fmtDate(last.t) + ') · average ' + fmt(avg(pts)) + ' over ' + pts.length + ' sessions'];
    };
    const readPick = (unit, fmt) => (p) => [h('b', null, fmt(p.v)), ' ' + unit + ' · ' + fmtDay(p.t) + ', ' + fmtTime(p.t)];
    const readLatest = (unit, fmt) => (vis) => {
      const pts = vis[0], last = pts[pts.length - 1];
      if (!last) return [];
      return [h('b', null, fmt(last.v)), ' ' + unit + ' latest (' + fmtDate(last.t) + ') · average ' + fmt(avg(pts)) + ' · ' + pts.length + ' readings'];
    };
    const charts = [];
    const sessCharts = [
      trendChart({ title: 'Average heart rate', unit: 'bpm, per session', series: [{ label: 'Avg HR', color: C.hr, pts: P(ses, 'start', 'avgHr') }], byCat: true, pickText: sessPick('bpm', n0), latestText: sessLatest('bpm', n0), open: true }),
      trendChart({ title: 'RMSSD', unit: 'ms, per session · higher is calmer', yLo: 0, series: [{ label: 'RMSSD', color: C.rmssd, pts: P(ses, 'start', 'rmssd') }], byCat: true, pickText: sessPick('ms', n1), latestText: sessLatest('ms', n1), open: true }),
      trendChart({ title: 'Breathing', unit: 'breaths per minute, per session', series: [{ label: 'Breathing', color: C.breaths, pts: P(ses, 'start', 'breathsAvg') }], byCat: true, pickText: sessPick('/min', n1), latestText: sessLatest('/min', n1), open: true }),
      trendChart({ title: 'Stress', unit: 'average per session, 0 to 100', yLo: 0, series: [{ label: 'Stress', color: C.stress, pts: P(ses, 'start', 'stressAvg') }], byCat: true, pickText: sessPick('of 100', n0), latestText: sessLatest('of 100', n0), open: true }),
    ];
    const bpSys = bp.filter((x) => ok(x.sys)).map((x) => ({ t: x.t, v: x.sys, raw: x })).sort((a, b) => a.t - b.t);
    const bpDia = bp.filter((x) => ok(x.dia)).map((x) => ({ t: x.t, v: x.dia, raw: x })).sort((a, b) => a.t - b.t);
    const bpText = (raw) => n0(raw.sys) + '/' + n0(raw.dia);
    const healthCharts = [
      trendChart({
        title: 'Blood pressure', unit: 'mmHg',
        series: [{ label: 'Systolic (top)', color: C.bp, pts: bpSys }, { label: 'Diastolic (bottom)', color: C.bpDia, pts: bpDia }],
        pickText: (p) => [h('b', null, bpText(p.raw)), ' mmHg' + (ok(p.raw.pulse) ? ' · pulse ' + n0(p.raw.pulse) : '') + ' · ' + fmtDay(p.t) + ', ' + fmtTime(p.t)],
        latestText: (vis) => {
          const all = vis[0], last = all[all.length - 1];
          if (!last) return [];
          const aS = avg(vis[0]), aD = avg(vis[1]);
          return [h('b', null, bpText(last.raw)), ' latest (' + fmtDate(last.t) + ') · average ' + n0(aS) + '/' + n0(aD) + ' · ' + all.length + ' readings'];
        },
      }),
      trendChart({ title: 'Blood sugar', unit: 'mg/dL', series: [{ label: 'Glucose', color: C.glucose, pts: P(d.glucose, 't', 'mgDl') }], pickText: readPick('mg/dL', n0), latestText: readLatest('mg/dL', n0) }),
      trendChart({ title: 'Weight', unit: 'lb', series: [{ label: 'Weight', color: C.weight, pts: P(d.weight, 't', 'lb') }], pickText: readPick('lb', f1), latestText: readLatest('lb', f1) }),
      trendChart({ title: 'Blood oxygen', unit: 'SpO2 %', yHi: 100, series: [{ label: 'SpO2', color: C.spo2, pts: P(d.spo2, 't', 'pct') }], pickText: readPick('%', n0), latestText: readLatest('%', n0) }),
    ];
    // BP latest text needs vis[0] nonempty; guard handled by trendChart (only called when any points).
    charts.push(...sessCharts, ...healthCharts);

    const allT = [];
    ses.forEach((x) => allT.push(x.start));
    [bp, d.glucose, d.weight, d.spo2].forEach((a) => (a || []).forEach((x) => x && ok(x.t) && allT.push(x.t)));
    const minT = allT.length ? Math.min(...allT) : Date.now() - 30 * 86400e3;

    function applyRange() {
      const now = Date.now();
      let a, b = now + 86400e3 * 0.5;
      if (trendRange === 'all') { a = minT - (now - minT) * 0.02 - 86400e3 * 0.5; }
      else a = now - (+trendRange) * 86400e3;
      charts.forEach((c) => { c.setRange(a, b); c.draw(); });
      rc(chips, ...[['30', '30 days'], ['90', '90 days'], ['all', 'All']].map(([k, label]) => h('button', {
        class: 'btn' + (k === trendRange ? ' on' : ''), 'aria-pressed': String(k === trendRange),
        onclick: () => { trendRange = k; localStorage.setItem('trendRange', k); applyRange(); },
      }, label)));
    }
    rc($app, head,
      h('div', { class: 'trend-section' }, h('h2', null, 'Sessions'), h('span', { class: 'small muted' }, 'One dot per session. ' + (window.matchMedia('(pointer: fine)').matches ? 'Click a dot to open it.' : 'Tap a dot to see it.'))),
      h('div', { class: 'trend-grid' }, sessCharts.map((c) => c.card)),
      h('div', { class: 'trend-section' }, h('h2', null, 'Health readings'), h('span', { class: 'small muted' }, 'Blood pressure, blood sugar, weight, and oxygen')),
      h('div', { class: 'trend-grid' }, healthCharts.map((c) => c.card)));
    applyRange();
    const resizeAll = () => charts.forEach((c) => c.resize());
    resizeAll();
    const ro = new ResizeObserver(resizeAll);
    ro.observe($app);
    window.addEventListener('resize', resizeAll);
    onCleanup(() => { ro.disconnect(); window.removeEventListener('resize', resizeAll); });
  }

  /* ================================================================== SARAH */
  let sarahRange = sessionStorage.getItem('sarahRange') || '7';
  let sarahQuery = '';
  let sarahTag = null;

  function rangeBounds(k) {
    const now = Date.now();
    const sod = new Date(); sod.setHours(0, 0, 0, 0);
    if (k === 'today') return [sod.getTime(), now];
    if (k === 'yesterday') { const y = new Date(sod); y.setDate(y.getDate() - 1); return [y.getTime(), sod.getTime() - 1]; }
    const f = new Date(sod); f.setDate(f.getDate() - (+k - 1));
    return [f.getTime(), now];
  }
  function dayLabel(t) {
    const today = new Date(); today.setHours(0, 0, 0, 0);
    const y = new Date(today); y.setDate(y.getDate() - 1);
    if (sameDay(t, today.getTime())) return 'Today · ' + fmtDate(t);
    if (sameDay(t, y.getTime())) return 'Yesterday · ' + fmtDate(t);
    return fmtDayLong(t);
  }

  async function viewSarah(alive) {
    document.title = 'Sarah · Sarah home base';
    const head = h('div', { class: 'page-head' }, h('div', null, h('h1', null, 'Talking with Sarah'), h('div', { class: 'sub' }, 'What you and Sarah said, from her memory on the home base')));
    const chips = h('div', { class: 'btn-row', role: 'toolbar', 'aria-label': 'Which days' });
    const search = h('input', { class: 'search', type: 'search', placeholder: 'Search what was said…', 'aria-label': 'Search the conversation', value: sarahQuery, autocomplete: 'off' });
    const stats = h('div', { class: 'mini-stats' });
    const tagsBox = h('div', { class: 'tag-list' });
    const tagsCard = h('section', { class: 'card' }, h('div', { class: 'card-head' }, h('h2', null, 'Tags')), tagsBox);
    const convo = h('section', { class: 'card convo' }, loadingEl('Loading the conversation…'));
    const side = h('div', { class: 'sarah-side' },
      h('section', { class: 'card stack' }, h('h2', null, 'Show'), chips, search),
      h('section', { class: 'card' }, stats),
      tagsCard);
    rc($app, head, h('div', { class: 'sarah-layout' }, side, convo));

    let lines = [];
    let req = 0;
    const stat = (v, l, color) => h('div', { class: 'stat' }, h('div', { class: 'v', style: color ? 'color:' + color : '' }, v), h('div', { class: 'l' }, l));

    function drawChips() {
      rc(chips, ...[['today', 'Today'], ['yesterday', 'Yesterday'], ['7', '7 days'], ['30', '30 days']].map(([k, label]) => h('button', {
        class: 'btn' + (k === sarahRange ? ' on' : ''), 'aria-pressed': String(k === sarahRange),
        onclick: () => { if (k === sarahRange) return; sarahRange = k; sessionStorage.setItem('sarahRange', k); sarahTag = null; drawChips(); load(); },
      }, label)));
    }
    function drawLines() {
      const q = sarahQuery.trim();
      const ql = q.toLowerCase();
      const shown = lines.filter((x) => (!ql || String(x.text || '').toLowerCase().includes(ql) || String(x.tag || '').toLowerCase().includes(ql)) && (!sarahTag || x.tag === sarahTag));
      const ben = lines.filter((x) => String(x.who).toLowerCase() !== 'sarah').length;
      const days = new Set(lines.map((x) => new Date(x.t).toDateString())).size;
      rc(stats, 
        stat(q || sarahTag ? shown.length + ' of ' + lines.length : String(lines.length), q || sarahTag ? 'lines match' : 'lines'),
        stat(String(days), days === 1 ? 'day' : 'days'),
        stat(String(ben), 'from Ben', C.blue || '#4fc3f7'),
        stat(String(lines.length - ben), 'from Sarah', '#f6b26b'));
      // tags
      const tc = {};
      lines.forEach((x) => { if (x.tag) tc[x.tag] = (tc[x.tag] || 0) + 1; });
      const tags = Object.keys(tc).sort((a, b) => tc[b] - tc[a]);
      tagsCard.style.display = tags.length ? '' : 'none';
      rc(tagsBox, ...tags.map((tg) => h('button', {
        class: 'btn' + (tg === sarahTag ? ' on' : ''), 'aria-pressed': String(tg === sarahTag),
        onclick: () => { sarahTag = sarahTag === tg ? null : tg; drawLines(); },
      }, tg, h('span', { class: 'count' }, tc[tg]))));

      if (!lines.length) {
        rc(convo, h('div', { class: 'msg' }, sarahRange === 'today' ? 'Nothing said with Sarah yet today.' : 'No conversation in this stretch.'));
        return;
      }
      if (!shown.length) {
        rc(convo, h('div', { class: 'msg' }, 'Nothing matches', q ? ' "' + q + '"' : '', sarahTag ? ' with the tag ' + sarahTag : '', '. ',
          h('button', { class: 'btn', onclick: () => { sarahQuery = ''; search.value = ''; sarahTag = null; drawLines(); } }, 'Clear search')));
        return;
      }
      // group by day, newest day first, lines in order within the day
      const groups = [];
      const byDay = new Map();
      shown.forEach((x) => {
        const k = new Date(x.t).toDateString();
        if (!byDay.has(k)) { const g = { t: x.t, items: [] }; byDay.set(k, g); groups.push(g); }
        byDay.get(k).items.push(x);
      });
      groups.sort((a, b) => b.t - a.t);
      const frag = [];
      groups.forEach((g) => {
        frag.push(h('div', { class: 'day-sep' }, dayLabel(g.t)));
        const box = h('div', { class: 'talk' });
        g.items.forEach((x) => {
          const sarah = String(x.who).toLowerCase() === 'sarah';
          box.append(h('div', { class: 'talk-item ' + (sarah ? 'sarah' : 'ben') },
            h('div', { class: 'who' }, h('span', null, sarah ? 'Sarah' : 'Ben'), h('span', { class: 'tm' }, fmtTime(x.t))),
            h('div', null, highlight(x.text, q)),
            x.tag && h('div', { class: 'tag' }, h('span', { class: 'chip mk' }, x.tag))));
        });
        frag.push(box);
      });
      rc(convo, ...frag);
    }
    async function load() {
      const my = ++req;
      rc(convo, loadingEl('Loading the conversation…'));
      const [a, b] = rangeBounds(sarahRange);
      let d;
      try { d = await api('/api/memory?from=' + a + '&to=' + b); } catch (e) {
        if (alive() && my === req) rc(convo, errorEl(e, load));
        return;
      }
      if (!alive() || my !== req) return;
      lines = (d.lines || []).filter((x) => x && ok(x.t)).sort((p, q) => p.t - q.t);
      drawLines();
    }
    let deb = 0;
    search.addEventListener('input', () => { clearTimeout(deb); deb = setTimeout(() => { sarahQuery = search.value; drawLines(); }, 120); });
    onCleanup(() => clearTimeout(deb));
    drawChips();
    load();
  }

  /* ================================================================== HOME BASE */
  let pairState = null; // survives page switches: {code, expiresAt, link}

  async function viewHome(alive) {
    document.title = 'Home base · Sarah home base';
    const head = h('div', { class: 'page-head' }, h('div', null, h('h1', null, 'Home base'), h('div', { class: 'sub' }, 'This PC, what it stores, and the phones that talk to it')));
    rc($app, head, loadingEl('Checking the home base…'));
    let st;
    try { st = await api('/api/status'); } catch (e) {
      if (alive()) rc($app, head, errorEl(e, route), pairCard(alive));
      return;
    }
    if (!alive()) return;
    lastStatus = st;
    const row = (k, v) => h('div', { class: 'row' }, h('span', { class: 'k' }, k), h('span', { class: 'v' }, v));
    const big = (v, unit, l) => h('div', { class: 'stat' }, h('div', { class: 'v' }, v, unit && h('small', null, unit)), h('div', { class: 'l' }, l));
    const ls = st.lastSync;
    const statusCard = h('section', { class: 'card a-status' },
      h('div', { class: 'card-head' }, h('h2', null, st.name || 'Sarah home base'), h('span', { class: 'chip', style: 'color:#3ddc84;background:rgba(61,220,132,.12)' }, '● Running')),
      h('div', { class: 'big-nums' }, big(n0(st.sessions), null, 'sessions stored'), big(n0(st.diskFreeGb), 'GB', 'disk space free')),
      h('div', { class: 'rows' },
        row('Last sync', ls && ok(ls.at)
          ? h('span', null, ls.sessionId ? h('a', { href: '#/session/' + encodeURIComponent(ls.sessionId) }, ls.title || 'Session') : (ls.title || 'Session'), h('br'), h('span', { class: 'muted small' }, ago(ls.at) + ' · ' + fmtDay(ls.at) + ', ' + fmtTime(ls.at)))
          : 'Nothing synced yet'),
        row('Data folder', h('code', { style: 'font-family:var(--mono);font-size:14px' }, st.dataDir || '—')),
        row('Version', st.version || '—')));
    const br = st.brain || {};
    const brainCard = h('section', { class: 'card a-brain' },
      h('div', { class: 'card-head' }, h('h2', null, "Sarah's brain")),
      h('div', { class: 'rows' },
        row('Key present', br.hasKey ? h('span', { class: 'yes' }, 'Yes') : h('span', null, h('span', { class: 'no' }, 'No'), h('br'), h('span', { class: 'muted small' }, "Sarah can't chat here until a key is added"))),
        row('Model', br.model || '—'),
        row('Chats so far', n0(br.chats)),
        row('Last chat', ok(br.lastChatAt) ? ago(br.lastChatAt) : 'None yet'),
        row('Memory', ok(st.memoryLines) ? n0(st.memoryLines) + ' lines' : '—')));
    const devs = (st.devices || []).slice().sort((a, b) => (b.lastSeen || 0) - (a.lastSeen || 0));
    const phoneIco = '<svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="#8b9aa7" stroke-width="2" stroke-linecap="round"><rect x="6" y="2" width="12" height="20" rx="3"/><path d="M11 18h2"/></svg>';
    const devCard = h('section', { class: 'card a-devices' },
      h('div', { class: 'card-head' }, h('h2', null, 'Paired devices'), h('span', { class: 'small muted' }, devs.length ? String(devs.length) : '')),
      devs.length ? h('div', null, devs.map((dv) => {
        const live = ok(dv.lastSeen) && Date.now() - dv.lastSeen < 15 * 60e3;
        const ico = h('div', { class: 'ico' }); ico.innerHTML = phoneIco;
        return h('div', { class: 'device' }, ico,
          h('div', { style: 'min-width:0' },
            h('div', { class: 'nm' }, dv.name || 'Phone'),
            h('div', { class: 'dt' }, h('span', { class: 'on-dot' + (live ? ' live' : '') }), ok(dv.lastSeen) ? 'Last seen ' + ago(dv.lastSeen) : 'Not seen yet', ok(dv.pairedAt) ? ' · paired ' + fmtDate(dv.pairedAt, true) : '')));
      })) : h('div', { class: 'msg' }, 'No phones paired yet. Use "Pair a phone" to add one.'));
    const rec = st.records || {};
    const recBox = (v, l, color) => h('div', { class: 'rec' }, h('div', { class: 'v' }, n0(v)), h('div', { class: 'l' }, h('i', { style: 'background:' + color }), l));
    const recCard = h('section', { class: 'card a-records' },
      h('div', { class: 'card-head' }, h('h2', null, 'Health records stored')),
      h('div', { class: 'rec-grid' },
        recBox(rec.bp, 'Blood pressure', C.bp), recBox(rec.glucose, 'Blood sugar', C.glucose),
        recBox(rec.body, 'Weight and body', C.weight), recBox(rec.spo2, 'Blood oxygen', C.spo2)));
    rc($app, head, h('div', { class: 'home-grid' }, statusCard, brainCard, pairCard(alive), devCard, recCard));
  }

  function pairCard(alive) {
    const body = h('div', { class: 'pair' });
    const card = h('section', { class: 'card a-pair', style: 'display:flex;flex-direction:column' },
      h('div', { class: 'card-head' }, h('h2', null, 'Pair a phone')),
      body,
      h('div', { class: 'tailnet' }, 'Only devices on your Tailscale network can open this page or pair with it.'));
    let timer = 0;
    onCleanup(() => clearInterval(timer));
    function intro(err) {
      rc(body,
        h('ol', { class: 'steps' },
          h('li', null, 'Get a one-time code here.'),
          h('li', null, 'On the phone, tap ', h('b', null, 'Open in Sarah Monitor'), ', or type the code into Sarah Monitor.'),
          h('li', null, 'The phone shows up under Paired devices.')),
        err && errorEl(err),
        h('button', { class: 'btn big primary', onclick: getCode }, 'Get a pairing code'));
    }
    async function getCode(ev) {
      const btn = ev && ev.currentTarget;
      if (btn) { btn.disabled = true; btn.textContent = 'Getting a code…'; }
      try {
        pairState = await api('/api/pair-code', { method: 'POST', headers: { Accept: 'application/json' }, body: '' });
      } catch (e) {
        if (alive()) intro(e);
        return;
      }
      if (alive()) showCode();
    }
    function showCode() {
      const p = pairState;
      const exp = h('div', { class: 'exp' });
      const copyBtn = h('button', { class: 'btn', onclick: async () => {
        try { await navigator.clipboard.writeText(p.code); copyBtn.textContent = 'Copied'; } catch (e) { copyBtn.textContent = 'Select the code to copy'; }
        setTimeout(() => { copyBtn.textContent = 'Copy code'; }, 1800);
      } }, 'Copy code');
      rc(body, 
        h('div', { class: 'pair-code', 'aria-label': 'Pairing code' }, p.code || '—'),
        p.link ? h('a', { class: 'btn big primary', href: p.link }, 'Open in Sarah Monitor') : null,
        exp,
        h('div', { class: 'btn-row', style: 'justify-content:center' }, copyBtn, h('button', { class: 'btn', onclick: getCode }, 'New code')),
        h('div', { class: 'muted small', style: 'text-align:center' }, 'On the phone, tap Open in Sarah Monitor. On another screen, type the code into Sarah Monitor.'));
      const tick = () => {
        const left = (p.expiresAt || 0) - Date.now();
        if (!ok(p.expiresAt)) { exp.textContent = 'The code expires in 10 minutes.'; return; }
        if (left <= 0) {
          clearInterval(timer);
          exp.className = 'exp gone';
          exp.textContent = 'This code expired. Get a new one.';
          return;
        }
        const m = Math.floor(left / 60000), s = Math.floor(left / 1000) % 60;
        exp.className = 'exp';
        exp.textContent = 'The code expires in 10 minutes (at ' + fmtTime(p.expiresAt) + '). ' + m + ':' + String(s).padStart(2, '0') + ' left.';
      };
      clearInterval(timer);
      tick();
      timer = setInterval(tick, 1000);
    }
    if (pairState && pairState.expiresAt > Date.now()) showCode(); else intro();
    return card;
  }

  route();
})();
