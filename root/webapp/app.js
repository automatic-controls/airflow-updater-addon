'use strict';
(() => {

  /* ------------------------------------------------------------------ */
  /*  Helpers                                                            */
  /* ------------------------------------------------------------------ */

  const API = 'api'; // relative to this page, so it works under whatever context path the add-on is served from
  const MAX_UPLOAD_BYTES = 10 * 1024 * 1024;
  const SVG_NS = 'http://www.w3.org/2000/svg';

  const $ = id => document.getElementById(id);

  /** Creates an icon referencing the sprite defined in index.html. */
  function icon(name, cls) {
    const svg = document.createElementNS(SVG_NS, 'svg');
    svg.setAttribute('class', 'icon' + (cls ? ' ' + cls : ''));
    const use = document.createElementNS(SVG_NS, 'use');
    use.setAttribute('href', '#i-' + name);
    svg.appendChild(use);
    return svg;
  }

  /** Tiny hyperscript helper. Text is always inserted as text nodes, never parsed as HTML. */
  function h(tag, props, ...kids) {
    const el = document.createElement(tag);
    if (props) {
      for (const [k, v] of Object.entries(props)) {
        if (v == null || v === false) continue;
        if (k === 'class') el.className = v;
        else if (k.startsWith('on')) el.addEventListener(k.slice(2), v);
        else if (v === true) el.setAttribute(k, '');
        else el.setAttribute(k, v);
      }
    }
    for (const kid of kids.flat(Infinity)) {
      if (kid == null || kid === false) continue;
      el.append(kid.nodeType ? kid : document.createTextNode(String(kid)));
    }
    return el;
  }

  const plural = (n, one, many) => `${n.toLocaleString()} ${n === 1 ? one : (many || one + 's')}`;

  function fmtSize(bytes) {
    if (bytes < 1024) return bytes + ' B';
    if (bytes < 1024 * 1024) return (bytes / 1024).toFixed(1) + ' KB';
    return (bytes / 1024 / 1024).toFixed(1) + ' MB';
  }

  function toast(message, kind) {
    const el = h('div', { class: 'toast' + (kind ? ' ' + kind : '') }, icon(kind === 'error' ? 'error' : 'ok'), h('span', null, message));
    $('toasts').append(el);
    setTimeout(() => {
      el.classList.add('out');
      setTimeout(() => el.remove(), 300);
    }, kind === 'error' ? 7000 : 4000);
  }

  function download(blob, name) {
    const url = URL.createObjectURL(blob);
    const a = h('a', { href: url, download: name });
    document.body.append(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 10000);
  }

  /** Copies text to the clipboard. WebCTRL is often served over plain HTTP, where navigator.clipboard is unavailable. */
  async function copyText(text) {
    try {
      if (navigator.clipboard && window.isSecureContext) {
        await navigator.clipboard.writeText(text);
        return true;
      }
    } catch (e) { /* fall through */ }
    const ta = h('textarea', { style: 'position:fixed;opacity:0' });
    ta.value = text;
    document.body.append(ta);
    ta.select();
    let ok = false;
    try { ok = document.execCommand('copy'); } catch (e) { /* ignore */ }
    ta.remove();
    return ok;
  }

  /* ------------------------------------------------------------------ */
  /*  Server communication                                               */
  /* ------------------------------------------------------------------ */

  async function request(body) {
    try {
      return await fetch(API, {
        method: 'POST',
        body,
        credentials: 'same-origin',
        headers: { 'X-Requested-With': 'XMLHttpRequest' }
      });
    } catch (e) {
      if (e && e.name === 'NotReadableError') {
        throw new Error('The file could not be read. Please choose it again.');
      }
      throw new Error('Unable to reach the server. Check your connection and try again.');
    }
  }

  async function readError(res) {
    let data = null;
    try { data = await res.json(); } catch (e) { /* not JSON */ }
    const err = new Error((data && data.message) || `The server returned an error (HTTP ${res.status}).`);
    err.data = data;
    return err;
  }

  async function requestJson(body) {
    const res = await request(body);
    if (!res.ok) throw await readError(res);
    try {
      return await res.json();
    } catch (e) {
      throw new Error('The server sent an unexpected response. Your session may have expired, so try reloading the page.');
    }
  }

  function formBody(fields) {
    const p = new URLSearchParams();
    for (const [k, v] of Object.entries(fields)) {
      if (v == null) continue;
      for (const x of Array.isArray(v) ? v : [v]) p.append(k, x);
    }
    return p;
  }

  /* ------------------------------------------------------------------ */
  /*  Geographic tree                                                    */
  /* ------------------------------------------------------------------ */

  const treeEl = $('tree');
  let root = null;
  /** Active press-and-drag selection, or null. */
  let drag = null;

  class TreeNode {
    constructor(info, parent) {
      this.path = info.path;
      this.name = info.name;
      this.type = info.type; // root | area | equipment
      this.parent = parent;
      this.leaf = info.type === 'equipment';
      this.children = [];
      this.loaded = false;
      this.loading = false;
      this.open = false;
      this.checked = false; // true when the node's entire subtree is selected
      this.mixed = false;   // true when only part of the subtree is selected
      this.build();
    }

    build() {
      const kind = this.type === 'root' ? 'site' : this.type === 'area' ? 'folder' : 'box';

      this.twisty = h('button', {
        type: 'button', class: 'twisty' + (this.leaf ? ' spacer' : ''), tabindex: '-1', 'aria-hidden': 'true',
        onclick: () => this.toggle()
      }, icon('chevron'));

      this.cb = h('button', {
        type: 'button', class: 'cb', role: 'checkbox', 'aria-checked': 'false', 'aria-label': 'Select ' + this.name,
        onmousedown: e => {
          if (e.button !== 0) return;
          e.preventDefault(); // keeps the text selection and focus untouched while dragging
          const nodes = visibleNodes();
          drag = { value: !this.checked, nodes, last: nodes.indexOf(this) };
          setChecked(this, drag.value);
        },
        // Mouse clicks are handled on mousedown; this is for keyboard activation (detail === 0).
        onclick: e => { if (e.detail === 0) setChecked(this, !this.checked); }
      });

      this.labelEl = h('button', {
        type: 'button', class: 'label', title: this.name, tabindex: this.leaf ? '-1' : null,
        'aria-expanded': this.leaf ? null : 'false',
        onclick: () => this.leaf ? setChecked(this, !this.checked) : this.toggle()
      }, this.name);

      this.row = h('div', {
        class: 'row',
        onmouseenter: e => {
          if (!drag) return;
          if (e.buttons & 1) dragTo(this);
          else drag = null; // the button was released outside the window
        }
      }, this.twisty, this.cb, h('span', { class: 'kind' }, icon(kind)), this.labelEl);

      this.ul = h('ul', { hidden: true });
      this.li = h('li', { class: 'node ' + this.type }, this.row, this.leaf ? null : this.ul);
      this.refreshView();
    }

    refreshView() {
      this.cb.setAttribute('aria-checked', this.checked ? 'true' : this.mixed ? 'mixed' : 'false');
      this.cb.replaceChildren(...(this.checked ? [icon('check')] : this.mixed ? [icon('minus')] : []));
      this.row.classList.toggle('on', this.checked);
    }

    /** Recomputes this node's state from its (loaded) children. */
    updateFromChildren() {
      if (!this.children.length) return;
      const all = this.children.every(c => c.checked);
      this.checked = all;
      this.mixed = !all && this.children.some(c => c.checked || c.mixed);
      this.refreshView();
    }

    setOpen(open) {
      this.open = open;
      this.li.classList.toggle('open', open);
      this.labelEl.setAttribute('aria-expanded', String(open));
      this.ul.hidden = !open;
    }

    async toggle() {
      if (this.leaf || this.loading) return;
      if (this.open) {
        this.setOpen(false);
        return;
      }
      this.setOpen(true);
      if (!this.loaded) await this.load();
    }

    async load() {
      this.loading = true;
      this.twisty.classList.add('loading');
      try {
        const data = await requestJson(formBody({ action: 'children', path: this.path }));
        this.children = data.children.map(info => new TreeNode(info, this));
        for (const c of this.children) {
          c.checked = this.checked; // children inherit a fully selected parent
          c.refreshView();
        }
        this.ul.replaceChildren(...this.children.map(c => c.li));
        if (!this.children.length) {
          this.ul.replaceChildren(h('li', { class: 'tree-state empty' }, 'No areas or equipment'));
        }
        this.loaded = true;
        onSelectionChanged();
      } catch (e) {
        this.setOpen(false);
        toast(`Could not load "${this.name}": ${e.message}`, 'error');
      } finally {
        this.loading = false;
        this.twisty.classList.remove('loading');
      }
    }
  }

  /** Nodes currently on screen, in display order. */
  function visibleNodes() {
    const out = [];
    const walk = n => {
      out.push(n);
      if (n.open) n.children.forEach(walk);
    };
    if (root) walk(root);
    return out;
  }

  /**
   * Extends a press-and-drag selection to the given node.
   * A fast mouse can skip over rows, so every row between the previous and current position is included.
   */
  function dragTo(node) {
    const to = drag.nodes.indexOf(node);
    if (to < 0) return;
    const [lo, hi] = drag.last < to ? [drag.last, to] : [to, drag.last];
    for (let i = lo; i <= hi; i++) applyChecked(drag.nodes[i], drag.value);
    drag.last = to;
    onSelectionChanged();
  }

  function setSubtree(node, value) {
    node.checked = value;
    node.mixed = false;
    node.refreshView();
    node.children.forEach(c => setSubtree(c, value));
  }

  /** Updates a node, its descendants, and its ancestors without refreshing the rest of the page. */
  function applyChecked(node, value) {
    setSubtree(node, value);
    for (let p = node.parent; p; p = p.parent) p.updateFromChildren();
  }

  function setChecked(node, value) {
    applyChecked(node, value);
    onSelectionChanged();
  }

  function collapseAll(node) {
    for (const c of node.children) {
      c.setOpen(false);
      collapseAll(c);
    }
  }

  /**
   * Arrow-key navigation, so a large tree does not need a Tab stop per row.
   * Up/Down/Home/End move between visible rows (staying on the checkboxes or on the names),
   * Right expands an area or moves into it, and Left collapses it or moves to its parent.
   */
  treeEl.addEventListener('keydown', e => {
    if (e.altKey || e.ctrlKey || e.metaKey || e.shiftKey) return;
    const btn = e.target.closest && e.target.closest('button.cb, button.label');
    if (!btn) return;
    const onBox = btn.classList.contains('cb');
    const nodes = visibleNodes();
    const i = nodes.findIndex(n => (onBox ? n.cb : n.labelEl) === btn);
    if (i < 0) return;
    const node = nodes[i];
    const go = n => { if (n) (onBox ? n.cb : n.labelEl).focus(); };
    switch (e.key) {
      case 'ArrowDown': go(nodes[i + 1]); break;
      case 'ArrowUp': go(nodes[i - 1]); break;
      case 'Home': go(nodes[0]); break;
      case 'End': go(nodes[nodes.length - 1]); break;
      case 'ArrowRight':
        if (node.leaf) return;
        if (!node.open) node.toggle(); else go(node.children[0]);
        break;
      case 'ArrowLeft':
        if (!node.leaf && node.open) node.toggle(); else go(node.parent);
        break;
      default: return;
    }
    e.preventDefault();
  });

  /** The smallest set of paths covering the selection: a fully selected node stands in for its whole subtree. */
  function getSelection() {
    const out = [];
    const walk = n => {
      if (n.checked) out.push(n.path);
      else n.children.forEach(walk);
    };
    if (root) walk(root);
    return out;
  }

  async function initTree() {
    treeEl.replaceChildren(h('div', { class: 'tree-state' }, h('span', { class: 'twisty loading' }), 'Loading geographic tree…'));
    try {
      const info = await requestJson(formBody({ action: 'root' }));
      root = new TreeNode(info, null);
      treeEl.replaceChildren(h('ul', null, root.li));
      await root.toggle();
    } catch (e) {
      root = null;
      treeEl.replaceChildren(h('div', { class: 'tree-state error' },
        icon('error'), h('span', null, 'Unable to load the geographic tree: ' + e.message),
        h('button', { type: 'button', class: 'btn secondary sm', onclick: initTree }, icon('refresh'), 'Retry')));
    }
    onSelectionChanged();
  }

  /* ------------------------------------------------------------------ */
  /*  File selection                                                     */
  /* ------------------------------------------------------------------ */

  const drop = $('drop');
  const fileField = $('fileField');
  let file = null;

  function setFile(f) {
    if (f && f.size > MAX_UPLOAD_BYTES) {
      toast(`"${f.name}" is too large (${fmtSize(f.size)}). The limit is ${fmtSize(MAX_UPLOAD_BYTES)}.`, 'error');
      f = null;
    }
    file = f;
    if (!f) fileField.value = '';
    $('dropEmpty').hidden = !!f;
    $('dropFile').hidden = !f;
    drop.classList.toggle('has-file', !!f);
    if (f) {
      $('fileName').textContent = f.name;
      $('fileSize').textContent = fmtSize(f.size);
    }
    onSelectionChanged();
  }

  fileField.addEventListener('change', () => {
    // Cancelling the file dialog empties the input in some browsers; that should not discard the file already chosen.
    if (fileField.files.length) setFile(fileField.files[0]);
  });
  $('btnClearFile').addEventListener('click', e => { e.preventDefault(); e.stopPropagation(); setFile(null); });

  for (const ev of ['dragenter', 'dragover']) {
    drop.addEventListener(ev, e => { e.preventDefault(); drop.classList.add('over'); });
  }
  for (const ev of ['dragleave', 'dragend']) {
    drop.addEventListener(ev, () => drop.classList.remove('over'));
  }
  drop.addEventListener('drop', e => {
    e.preventDefault();
    drop.classList.remove('over');
    const f = e.dataTransfer && e.dataTransfer.files[0];
    if (f) setFile(f);
  });
  // A file dropped outside the drop zone would otherwise navigate away from the page.
  window.addEventListener('dragover', e => e.preventDefault());
  window.addEventListener('drop', e => e.preventDefault());

  /* ------------------------------------------------------------------ */
  /*  Button state                                                       */
  /* ------------------------------------------------------------------ */

  const btnPreview = $('btnPreview');
  const btnImport = $('btnImport');
  const btnExport = $('btnExport');
  let busy = null;
  let lastRun = null; // { sig, data } for the result currently displayed

  function signature() {
    return JSON.stringify([getSelection(), file && [file.name, file.size, file.lastModified]]);
  }

  function setRequirement(id, met) {
    const li = $(id);
    li.classList.toggle('met', met);
    li.querySelector('use').setAttribute('href', met ? '#i-ok' : '#i-circle');
  }

  function onSelectionChanged() {
    const sel = getSelection();
    const chip = $('selCount');
    chip.textContent = !sel.length ? 'None selected' : root && root.checked ? 'Entire tree' : plural(sel.length, 'selection');
    chip.classList.toggle('active', sel.length > 0);
    setRequirement('reqLoc', sel.length > 0);
    setRequirement('reqFile', !!file);
    btnPreview.disabled = btnImport.disabled = !(sel.length && file && !busy);
    btnExport.disabled = !(sel.length && !busy);
    updateStale();
  }

  function setBusy(btn) {
    busy = btn;
    for (const b of [btnPreview, btnImport, btnExport]) {
      b.classList.toggle('busy', b === btn);
      b.setAttribute('aria-busy', String(b === btn));
    }
    onSelectionChanged();
  }

  /* ------------------------------------------------------------------ */
  /*  Import / export / template                                         */
  /* ------------------------------------------------------------------ */

  async function runImport(dryRun) {
    const sel = getSelection();
    if (!sel.length || !file || busy) return;
    setBusy(dryRun ? btnPreview : btnImport);
    const sig = signature();
    const body = new FormData();
    body.append('action', 'import');
    body.append('dryRun', String(dryRun));
    sel.forEach(p => body.append('loc', p));
    body.append('file', file, file.name);
    try {
      const data = await requestJson(body);
      lastRun = { sig, data };
      renderResults(data);
      if (data.status === 'ok' && data.applied) toast(data.message);
    } catch (e) {
      lastRun = { sig, data: null };
      renderResults({ status: 'error', dryRun, applied: false, message: e.message });
    } finally {
      setBusy(null);
    }
  }

  async function runExport() {
    const sel = getSelection();
    if (!sel.length || busy) return;
    setBusy(btnExport);
    try {
      const res = await request(formBody({ action: 'export', loc: sel }));
      if (!res.ok) throw await readError(res);
      if (res.headers.get('X-Row-Count') === null) {
        throw new Error('The server sent an unexpected response. Your session may have expired, so try reloading the page.');
      }
      const rows = Number(res.headers.get('X-Row-Count'));
      const unresolved = Number(res.headers.get('X-Unresolved-Count'));
      const unreadable = Number(res.headers.get('X-Skipped-Count'));
      if (!rows) {
        toast('No equipment with an airflow microblock was found in the selected locations.', 'error');
      } else {
        download(await res.blob(), 'AirflowParams.csv');
        toast(`Exported ${plural(rows, 'row')}.`);
      }
      if (unreadable) toast(`${plural(unreadable, 'equipment', 'equipment')} could not be exported because ${unreadable === 1 ? 'its' : 'their'} current values could not be read.`, 'error');
      if (unresolved) toast(`${plural(unresolved, 'selected location')} could not be resolved and ${unresolved === 1 ? 'was' : 'were'} skipped.`, 'error');
    } catch (e) {
      toast(e.message, 'error');
    } finally {
      setBusy(null);
    }
  }

  const EXAMPLE = $('example').textContent.replace(/\r?\n/g, '\n');
  const HEADER = ['Tag Name', 'Manufacturer Specified Airflow', 'Cooling Max Airflow', 'Occupied Min Airflow', 'Heating Max Airflow', 'Auxiliary Heat Min Airflow', 'Unoccupied Min Airflow'].join(',');

  /* ------------------------------------------------------------------ */
  /*  Results                                                            */
  /* ------------------------------------------------------------------ */

  const resultsEl = $('results');
  const COLS = [
    ['Mfr. specified', 'Manufacturer Specified Airflow'],
    ['Cool max', 'Cooling Max Airflow'],
    ['Occ. min', 'Occupied Min Airflow'],
    ['Heat max', 'Heating Max Airflow'],
    ['Aux heat min', 'Auxiliary Heat Min Airflow'],
    ['Unocc. min', 'Unoccupied Min Airflow']
  ];

  /** "2, 3, 4, 7" -> "2–4, 7" */
  function compressRanges(nums) {
    const parts = [];
    for (let i = 0; i < nums.length;) {
      let j = i;
      while (j + 1 < nums.length && nums[j + 1] === nums[j] + 1) j++;
      parts.push(j > i + 1 ? `${nums[i]}–${nums[j]}` : nums.slice(i, j + 1).join(', '));
      i = j + 1;
    }
    return parts.join(', ');
  }

  function valueCell(v) {
    if (v.new == null) return h('td', null, h('span', { class: 'none', title: 'Not specified in the CSV file (left unchanged)' }, '—'));
    if (!v.changed) return h('td', null, h('span', { class: 'same', title: 'Already set to this value' }, v.new));
    const hadOld = v.old != null && String(v.old).trim() !== '';
    return h('td', null, h('span', { class: 'delta' },
      hadOld ? [h('del', null, v.old), icon('arrow')] : null,
      h('ins', null, v.new)));
  }

  /** Explains the cells of the results table, using the same markup as the cells themselves. */
  function legend(applied) {
    return h('p', { class: 'unit legend' },
      'Airflow values are in cfm. ',
      h('span', { class: 'delta' }, h('del', null, 'old'), icon('arrow'), h('ins', null, 'new')),
      applied ? ' the value was replaced. ' : ' the value will be replaced. ',
      h('span', { class: 'delta' }, h('ins', null, 'new')),
      ' alone means the parameter had no value before. ',
      h('span', { class: 'same' }, '123'),
      ' already matches the file. ',
      h('span', { class: 'none' }, '—'),
      ' means the file does not specify it, so it is left unchanged.');
  }

  function section(title, count, badgeClass, ...content) {
    return h('div', { class: 'sec' },
      h('div', { class: 'sec-head' }, h('h3', null, title), h('span', { class: 'badge ' + badgeClass }, count)),
      content);
  }

  function renderResults(d) {
    const s = d.stats || { rows: 0, scanned: 0, matched: 0, unmatched: 0, skipped: 0 };
    const changes = d.changes || [];
    const duplicates = d.duplicates || [];
    const unmatched = d.unmatched || [];
    const skipped = d.skipped || [];
    const warnings = d.warnings || [];
    const anyChange = changes.some(c => c.values.some(v => v.changed));

    let kind, title, ico;
    if (d.status !== 'ok') { kind = 'error'; title = 'Nothing was changed'; ico = 'error'; }
    else if (d.applied) { kind = 'ok'; title = 'Import complete'; ico = 'ok'; }
    else if (d.dryRun && anyChange) { kind = ''; title = 'Preview — nothing has been written yet'; ico = 'eye'; }
    else { kind = 'warn'; title = 'Nothing to change'; ico = 'info'; }

    const banner = h('div', { class: 'banner ' + kind },
      icon(ico),
      h('div', { class: 'b-text' }, h('h2', null, title), h('p', null, d.message)),
      d.status === 'ok' && d.dryRun && anyChange
        ? h('button', { type: 'button', class: 'btn primary apply', onclick: () => runImport(false) }, icon('play'), 'Apply these changes')
        : null);

    const parts = [banner, h('p', { class: 'stale-note', hidden: true }, icon('warn'), 'The selections or file have changed since this result was produced.')];

    if (d.stats) {
      const stat = (n, label, cls) => h('div', { class: 'stat ' + (cls || '') }, h('b', null, n.toLocaleString()), h('span', null, label));
      parts.push(h('div', { class: 'stats' },
        stat(s.rows + s.skipped, 'CSV rows'),
        stat(s.scanned, 'Equipment searched'),
        stat(s.matched, 'Matched', s.matched ? 'good' : ''),
        stat(s.unmatched, 'Tags not found', s.unmatched ? 'meh' : ''),
        stat(s.skipped, 'Rows skipped', s.skipped ? 'meh' : '')));
    }

    const body = h('div', { class: 'res-body' });

    if (duplicates.length) {
      body.append(section('Ambiguous tags', duplicates.length, 'bad',
        h('p', { class: 'sub', style: 'margin-bottom:8px' }, 'Each tag below matched more than one piece of equipment. Make your selections on the geographic tree more restrictive.'),
        duplicates.map(x => h('div', { class: 'dup' }, h('strong', null, x.tag), h('ul', null, x.paths.map(p => h('li', null, p)))))));
    }

    if (changes.length) {
      const modified = changes.filter(c => c.values.some(v => v.changed)).length;
      const rows = changes.map(c => {
        const mod = c.values.some(v => v.changed);
        return h('tr', { class: mod ? '' : 'nomod', 'data-q': (c.tag + ' ' + c.path).toLowerCase() },
          h('td', null, h('span', { class: 'tag' }, c.tag), h('span', { class: 'path' }, c.path)),
          c.values.map(valueCell));
      });
      const badge = h('span', { class: 'badge good' }, `${modified} ${d.applied ? 'modified' : 'to modify'}`);
      const filter = h('input', {
        type: 'search', placeholder: 'Filter…', 'aria-label': 'Filter results',
        oninput: () => {
          const q = filter.value.trim().toLowerCase();
          let shown = 0;
          for (const tr of rows) {
            const hit = !q || tr.dataset.q.includes(q);
            tr.hidden = !hit;
            if (hit) shown++;
          }
          count.textContent = q ? `${shown} of ${changes.length} shown` : `${changes.length}`;
        }
      });
      const count = h('span', { class: 'badge' }, `${changes.length}`);
      body.append(h('div', { class: 'sec' },
        h('div', { class: 'sec-head' }, h('h3', null, 'Matched equipment'), count, badge,
          changes.length > 8 ? h('label', { class: 'search' }, icon('search'), filter) : null),
        h('div', { class: 'table-wrap' },
          h('table', { class: 'data' },
            h('thead', null, h('tr', null, h('th', null, 'Equipment'), COLS.map(([short, full]) => h('th', { title: full }, short)))),
            h('tbody', null, rows))),
        legend(d.applied)));
    }

    if (unmatched.length) {
      body.append(section('Tags not found', unmatched.length, 'meh',
        h('p', { class: 'sub', style: 'margin-bottom:8px' }, 'No equipment with a matching display name and an airflow microblock exists in the selected locations.'),
        h('div', { class: 'chips' }, unmatched.map(t => h('span', { class: 'chip' }, t)))));
    }

    if (skipped.length) {
      const groups = new Map();
      for (const k of skipped) {
        if (!groups.has(k.reason)) groups.set(k.reason, []);
        groups.get(k.reason).push(k.row);
      }
      body.append(section('Skipped CSV rows', skipped.length, 'meh',
        h('ul', { class: 'list' }, [...groups].map(([reason, nums]) =>
          h('li', null, h('span', { class: 'rows' }, (nums.length === 1 ? 'Row ' : 'Rows ') + compressRanges(nums)), h('span', null, reason))))));
    }

    if (warnings.length) {
      body.append(section('Warnings', warnings.length, 'meh',
        h('ul', { class: 'list warnings' }, warnings.map(w => h('li', null, icon('warn'), h('span', null, w))))));
    }

    parts.push(body);
    resultsEl.replaceChildren(...parts);
    resultsEl.hidden = false;
    resultsEl.classList.remove('stale');
    // The button which produced (or was replaced by) this result may be gone, so move keyboard and screen reader focus to the result.
    resultsEl.tabIndex = -1;
    resultsEl.focus({ preventScroll: true });
    resultsEl.scrollIntoView({ behavior: window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth', block: 'nearest' });
  }

  /** Dims the displayed result (and withdraws its Apply button) once the inputs that produced it have changed. */
  function updateStale() {
    if (!lastRun || resultsEl.hidden) return;
    const stale = lastRun.sig !== signature();
    resultsEl.classList.toggle('stale', stale);
    const note = resultsEl.querySelector('.stale-note');
    if (note) note.hidden = !stale;
    const apply = resultsEl.querySelector('.apply');
    if (apply) apply.hidden = stale;
  }

  /* ------------------------------------------------------------------ */
  /*  Wire up                                                            */
  /* ------------------------------------------------------------------ */

  $('btnSelectAll').addEventListener('click', () => root && setChecked(root, true));
  $('btnDeselect').addEventListener('click', () => root && setChecked(root, false));
  $('btnCollapse').addEventListener('click', () => root && collapseAll(root));
  btnPreview.addEventListener('click', () => runImport(true));
  btnImport.addEventListener('click', () => runImport(false));
  btnExport.addEventListener('click', runExport);

  $('btnTemplate').addEventListener('click', () => {
    download(new Blob([HEADER + '\n' + EXAMPLE + '\n'], { type: 'text/csv' }), 'AirflowTemplate.csv');
  });
  $('btnCopy').addEventListener('click', async () => {
    toast(await copyText(EXAMPLE) ? 'Example copied to the clipboard.' : 'Unable to copy. Select the text and copy it manually.', null);
  });

  document.addEventListener('mouseup', () => { drag = null; });
  window.addEventListener('blur', () => { drag = null; });

  onSelectionChanged();
  initTree();
})();
