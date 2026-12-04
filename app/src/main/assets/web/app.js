'use strict';
(function () {
  const $ = id => document.getElementById(id);
  const DRAG = 'application/x-tvfiles';
  const ARCHIVE = /\.(zip|7z|7z\.001)$/i;
  const PICTURE = /\.(jpe?g|png|gif|webp|bmp)$/i;
  // Files the TV can make a small picture of.
  const THUMBNAIL = /\.(jpe?g|png|gif|webp|bmp|heic|heif|avif|mp4|mkv|avi|mov|webm|ts|m4v|mpe?g|wmv|m2ts)$/i;
  const names = new Intl.Collator(undefined, { numeric: true, sensitivity: 'base' });

  let roots = [];
  let path = null;           // The folder shown.
  let heading = null;        // The folder last asked for, which may still be loading.
  let parent = null;
  let free = -1;
  let entries = [];          // As received.
  let view = [];             // Filtered and sorted, as shown.
  let chosen = new Set();    // Names.
  let cursor = null;
  let anchor = null;
  let sort = { key: 'name', down: false };
  let clipboard = null;      // { paths, move }
  let dragged = null;        // Paths being dragged within the page.
  let listing = 0;           // Only the newest request is shown.
  let measured = new Map();  // Folder name to { bytes, items, unreadable }.
  let measuring = 0;         // Only the newest measurement is followed.
  let icons = false;         // Icon view rather than details.

  // ---- Talking to the TV

  async function api(url, options) {
    options = options || {};
    const request = { method: options.method || 'GET', credentials: 'same-origin', headers: {} };
    if (options.body !== undefined) {
      request.method = 'POST';
      request.body = JSON.stringify(options.body);
      request.headers['Content-Type'] = 'application/json';
    }
    if (request.method !== 'GET') request.headers['X-TVFiles'] = '1';
    let response;
    try {
      response = await fetch(url, request);
    } catch (e) {
      throw new Error('Can\'t reach the TV. Is sharing still on?');
    }
    let data = {};
    try { data = await response.json(); } catch (e) { /* No details given. */ }
    if (!response.ok) {
      const error = new Error(data.message || 'The TV refused (' + response.status + ')');
      error.status = response.status;
      if (response.status === 401 && url !== '/api/login') showLogin();
      throw error;
    }
    return data;
  }

  const q = encodeURIComponent;

  // ---- Words

  function size(n) {
    if (n < 1024) return n + (n === 1 ? ' byte' : ' bytes');
    const units = ['KB', 'MB', 'GB', 'TB'];
    let i = -1;
    do { n /= 1024; i++; } while (n >= 1024 && i < units.length - 1);
    return (n >= 100 ? Math.round(n) : n.toFixed(1)) + ' ' + units[i];
  }

  function extension(name) {
    const i = name.lastIndexOf('.');
    return i <= 0 ? '' : name.slice(i + 1).toLowerCase();
  }

  function kind(e) {
    if (e.dir) return 'File folder';
    const ext = extension(e.name);
    return ext ? ext.toUpperCase() + ' file' : 'File';
  }

  const items = n => n.toLocaleString() + (n === 1 ? ' item' : ' items');

  /** An item's size, counting what is inside a measured folder. */
  const weight = e => e.dir && measured.has(e.name) ? measured.get(e.name).bytes : e.size;

  function count(paths) {
    return paths.length === 1 ? '"' + baseName(paths[0]) + '"' : paths.length + ' items';
  }

  /** What to call a folder: a drive by its name, anything else by its own. */
  function folderName(p) {
    const root = roots.find(r => r.path === p);
    return root ? root.name : baseName(p);
  }

  const join = (dir, name) => (dir.endsWith('/') ? dir : dir + '/') + name;
  const baseName = p => p.slice(p.lastIndexOf('/') + 1);
  const dirName = p => p.slice(0, p.lastIndexOf('/')) || '/';
  const within = (p, folder) => p === folder || p.startsWith(folder + '/');

  function element(tag, props, ...children) {
    const e = document.createElement(tag);
    Object.assign(e, props || {});
    for (const c of children) if (c !== null && c !== undefined) e.append(c);
    return e;
  }

  function icon(e) {
    const ns = 'http://www.w3.org/2000/svg';
    const svg = document.createElementNS(ns, 'svg');
    svg.setAttribute('viewBox', '0 0 24 24');
    const shape = (d, fill) => {
      const p = document.createElementNS(ns, 'path');
      p.setAttribute('d', d);
      p.setAttribute('fill', fill);
      svg.append(p);
    };
    if (e.dir) {
      shape('M2 5h7l2 2.5h11V19H2z', '#d9a441');
      shape('M2 9h20v10H2z', '#f2c55c');
    } else {
      const colour = ARCHIVE.test(e.name) ? '#b7672f' : PICTURE.test(e.name) ? '#3f8f5f' : '#6b7585';
      shape('M5 2h10l5 5v15H5z', colour);
      shape('M15 2l5 5h-5z', '#ffffff66');
    }
    return svg;
  }

  let toastTimer = null;
  function toast(text) {
    $('toast').textContent = text;
    $('toast').classList.remove('hidden');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => $('toast').classList.add('hidden'), 4000);
  }

  const complain = e => { if (e.status !== 401) toast(e.message); };

  // ---- Dialogs

  let dialogDone = null;

  /**
   * Shows a question. options: title, text, input, password, check, buttons [{label, value, style}].
   * Resolves with { value, input, checked }, or null when dismissed.
   */
  function ask(options) {
    closeDialog(null);
    return new Promise(resolve => {
      dialogDone = resolve;
      const form = $('dialog');
      form.replaceChildren(element('h2', { textContent: options.title }));
      if (options.text) form.append(element('p', { textContent: options.text }));
      let input = null;
      if (options.input !== undefined || options.password) {
        input = element('input', { type: options.password ? 'password' : 'text', value: options.input || '' });
        input.spellcheck = false;
        form.append(input);
      }
      let check = null;
      if (options.check) {
        check = element('input', { type: 'checkbox', checked: true });
        form.append(element('label', { className: 'check' }, check, ' ' + options.check));
      }
      const bar = element('div', { className: 'buttons' });
      const buttons = options.buttons || [{ label: 'OK', value: 'ok', style: 'primary' }];
      const answer = value => closeDialog({ value, input: input && input.value, checked: !!(check && check.checked) });
      bar.append(element('button', { type: 'button', textContent: 'Cancel', onclick: () => closeDialog(null) }));
      for (const b of buttons) {
        bar.append(element('button', {
          type: 'button', textContent: b.label, className: b.style || '', onclick: () => answer(b.value)
        }));
      }
      form.append(bar);
      const main = buttons.find(b => b.style === 'primary') || buttons[0];
      form.onsubmit = e => { e.preventDefault(); answer(main.value); };
      // A form with several fields needs this for Enter to answer it.
      form.onkeydown = e => {
        if (e.key === 'Enter' && e.target.tagName === 'INPUT') { e.preventDefault(); answer(main.value); }
      };
      $('dialogBack').classList.remove('hidden');
      if (input) {
        input.focus();
        const dot = input.value.lastIndexOf('.');
        input.setSelectionRange(0, options.baseOnly && dot > 0 ? dot : input.value.length);
      } else {
        bar.lastChild.focus();
      }
    });
  }

  function closeDialog(result) {
    $('dialogBack').classList.add('hidden');
    const done = dialogDone;
    dialogDone = null;
    if (done) done(result);
  }

  const dialogOpen = () => !$('dialogBack').classList.contains('hidden');

  // ---- Signing in

  function showLogin() {
    if (!$('login').classList.contains('hidden')) return;
    closeDialog(null);
    closeMenu();
    closeViewer();
    closeStorage();
    $('app').classList.add('hidden');
    $('login').classList.remove('hidden');
    $('pin').value = '';
    $('pin').focus();
  }

  async function showApp() {
    $('login').classList.add('hidden');
    $('app').classList.remove('hidden');
    await loadRoots();
    path = heading = null;
    await open(fromAddress() || (roots[0] && roots[0].path));
    $('scroll').focus();
  }

  $('loginForm').onsubmit = async e => {
    e.preventDefault();
    $('loginError').textContent = '';
    try {
      await api('/api/login', { body: { pin: $('pin').value } });
      await showApp();
    } catch (error) {
      $('loginError').textContent = error.message;
      $('pin').select();
    }
  };

  $('signOut').onclick = async () => {
    if (uploading() && !confirm('Uploads are still going. Stop them and sign out?')) return;
    for (const job of uploads.slice()) job.cancel();
    try { await api('/api/logout', { body: {} }); } catch (e) { /* Signed out anyway. */ }
    showLogin();
  };

  // ---- Looking around

  async function loadRoots() {
    roots = (await api('/api/roots')).roots;
    drawDrives();
  }

  function rootOf(p) {
    let best = null;
    for (const r of roots) if (within(p, r.path) && (!best || r.path.length > best.path.length)) best = r;
    return best;
  }

  /**
   * Makes a list hold the wanted elements, leaving those already in place untouched, so that a
   * refresh never interrupts a click or a drag.
   */
  function reconcile(list, wanted) {
    const keep = new Set(wanted);
    for (const child of [...list.children]) if (!keep.has(child)) child.remove();
    wanted.forEach((e, i) => {
      if (list.children[i] !== e) list.insertBefore(e, list.children[i] || null);
    });
  }

  function drawDrives() {
    const here = path && rootOf(path);
    const old = new Map([...$('drives').children].map(b => [b.dataset.folder, b]));
    reconcile($('drives'), roots.map(r => {
      let b = old.get(r.path);
      if (!b) {
        b = element('button', { className: 'drive' }, element('span'), element('progress'), element('small'));
        b.dataset.folder = r.path;
        b.onclick = () => go(b.dataset.folder);
      }
      const [name, bar, room] = b.children;
      name.textContent = r.name;
      bar.max = r.total || 1;
      bar.value = Math.max(0, r.total - r.free);
      room.textContent = size(r.free) + ' free of ' + size(r.total);
      b.classList.toggle('here', here === r);
      return b;
    }));
  }

  function drawCrumbs() {
    const root = rootOf(path);
    const parts = [];
    let at = root ? root.path : '';
    if (root) parts.push([root.name, at]);
    for (const piece of path.slice(at.length).split('/').filter(Boolean)) {
      at = join(at, piece);
      parts.push([piece, at]);
    }
    $('crumbs').replaceChildren();
    parts.forEach(([label, target], i) => {
      if (i) $('crumbs').append(element('span', { textContent: '›' }));
      const b = element('button', { textContent: label, onclick: () => go(target) });
      b.dataset.folder = target;
      $('crumbs').append(b);
    });
  }

  function fromAddress() {
    try {
      return location.hash.length > 1 ? decodeURIComponent(location.hash.slice(1)) : null;
    } catch (e) {
      return null;
    }
  }

  /** Opens a folder, adding it to the browser's history so that Back works. */
  function go(target) {
    if (fromAddress() === target) open(target);
    else location.hash = q(target);
  }

  window.addEventListener('hashchange', () => {
    if ($('app').classList.contains('hidden')) return;
    closeViewer();
    closeStorage();
    const target = fromAddress();
    if (target && target !== heading) open(target);
  });

  /** Shows a folder, keeping the selection when it is the one already shown. */
  async function open(target, select, fresh) {
    if (!target) {
      entries = [];
      draw();
      return;
    }
    const mine = ++listing;
    heading = target;
    let data;
    try {
      data = await api('/api/list?path=' + q(target) + ($('showHidden').checked ? '&hidden=1' : ''));
    } catch (e) {
      if (mine !== listing) return;
      heading = path;
      complain(e);
      // Gone or refused: fall back to the folder above, or the first drive.
      if (e.status === 404 || e.status === 403) {
        const root = rootOf(target);
        if (root && target !== root.path) return open(dirName(target));
        if (roots[0] && target !== roots[0].path) return open(roots[0].path);
      }
      return;
    }
    if (mine !== listing) return;
    const same = data.path === path;
    path = data.path;
    parent = data.parent;
    free = data.free;
    entries = data.entries;
    if (fromAddress() !== path) history.replaceState(null, '', '#' + q(path));
    if (!same) {
      measured = new Map();
      chosen.clear();
      cursor = anchor = null;
      $('filter').value = '';
      $('scroll').scrollTop = 0;
    }
    if (select) {
      chosen = new Set([select]);
      cursor = anchor = select;
    }
    drawDrives();
    drawCrumbs();
    draw();
    if (select) reveal();
    measure(fresh);
  }

  /** Loads again, without overriding a folder that is still on its way. */
  function refresh(fresh) {
    if (!heading) return;
    loadRoots().catch(complain);
    return open(heading, undefined, fresh);
  }

  /** Fills in what the folders shown hold, asking the TV until it has measured them all. */
  async function measure(fresh) {
    const mine = ++measuring;
    if (!$('folderSizes').checked || path === null) return;
    const at = path;
    const url = '/api/sizes?path=' + q(at) + ($('showHidden').checked ? '&hidden=1' : '');
    for (let first = true; ; first = false) {
      let data;
      try {
        data = await api(url + (first && fresh ? '&fresh=1' : ''));
      } catch (e) {
        if (mine === measuring) complain(e);
        return;
      }
      if (mine !== measuring || at !== path) return;
      measured = new Map(Object.entries(data.folders));
      // Sorting by size waits for the last result, so that things don't keep moving about.
      if (data.done && sort.key === 'size') draw();
      else {
        for (const tr of $('rows').children) detail(tr);
        mark();
      }
      if (data.done) return;
      await wait(700);
    }
  }

  /** Writes what is known about an item's size into its row. */
  function detail(tr) {
    const e = view.find(x => x.name === tr.dataset.name);
    if (!e) return;
    const sizing = $('folderSizes').checked;
    const m = e.dir && sizing ? measured.get(e.name) : null;
    const room = m ? size(m.bytes) + (m.unreadable ? '+' : '') : '';
    tr.children[2].textContent = !e.dir ? size(e.size) : m ? room : sizing ? '…' : '';
    tr.children[3].textContent = m ? items(m.items) : kind(e);
    tr.querySelector('.under').textContent = !e.dir ? size(e.size)
      : m ? items(m.items) + ' · ' + room : sizing ? 'Measuring…' : 'Folder';
  }

  /** Gives a row its thumbnail, which the browser fetches once it scrolls near. */
  function thumbnail(tr) {
    const holder = tr.querySelector('.picture');
    const name = tr.dataset.name;
    if (!icons || holder.dataset.tried || tr.dataset.folder || !THUMBNAIL.test(name)) return;
    holder.dataset.tried = '1';
    const img = element('img', { loading: 'lazy', alt: '', draggable: false, className: 'hidden' });
    const fallback = holder.firstChild;
    img.onload = () => fallback.remove();
    img.onerror = () => img.remove();
    img.src = '/api/thumb?path=' + q(join(path, name));
    // A lazy picture that isn't displayed would never load.
    img.classList.remove('hidden');
    holder.append(img);
  }

  function draw() {
    const filter = $('filter').value.trim().toLowerCase();
    view = entries.filter(e => !filter || e.name.toLowerCase().includes(filter));
    const way = sort.down ? -1 : 1;
    view.sort((a, b) => {
      if (a.dir !== b.dir) return a.dir ? -1 : 1;
      let d = 0;
      if (sort.key === 'size') d = weight(a) - weight(b);
      else if (sort.key === 'modified') d = a.modified - b.modified;
      else if (sort.key === 'type') d = names.compare(kind(a), kind(b));
      return (d || names.compare(a.name, b.name)) * way;
    });
    // Only what is shown can be selected.
    const shown = new Set(view.map(e => e.name));
    chosen = new Set([...chosen].filter(n => shown.has(n)));
    if (cursor !== null && !shown.has(cursor)) cursor = null;
    if (anchor !== null && !shown.has(anchor)) anchor = null;
    const old = new Map([...$('rows').children].map(tr => [tr.dataset.key, tr]));
    reconcile($('rows'), view.map(e => {
      const key = [path, e.name, e.dir, e.size, e.modified].join('\n');
      const tr = old.get(key) || row(e);
      tr.dataset.key = key;
      return tr;
    }));
    $('empty').classList.toggle('hidden', view.length > 0);
    $('empty').textContent = filter ? 'Nothing here matches the filter'
      : 'This folder is empty. Drag files or folders here to upload them.';
    for (const th of document.querySelectorAll('th[data-sort]')) {
      th.classList.toggle('sorted', th.dataset.sort === sort.key);
      th.classList.toggle('down', sort.down);
    }
    $('sortBy').value = sort.key;
    for (const tr of $('rows').children) {
      detail(tr);
      thumbnail(tr);
    }
    mark();
  }

  function row(e) {
    const tick = element('input', { type: 'checkbox', tabIndex: -1 });
    tick.setAttribute('aria-label', 'Select ' + e.name);
    const tr = element('tr', { draggable: true, title: e.name },
      element('td', { className: 'tick' }, tick),
      element('td', { className: 'name' }, icon(e),
        element('span', { className: 'picture' }, icon(e)),
        element('span', { className: 'label', textContent: e.name }),
        element('span', { className: 'under' })),
      element('td', { className: 'right dim' }),
      element('td', { className: 'dim' }),
      element('td', { className: 'dim', textContent: e.modified > 0 ? new Date(e.modified).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' }) : '' }));
    tr.dataset.name = e.name;
    if (e.dir) tr.dataset.folder = join(path, e.name);
    return tr;
  }

  /** Shows what is selected, without rebuilding the rows. */
  function mark() {
    for (const tr of $('rows').children) {
      const name = tr.dataset.name;
      const on = chosen.has(name);
      tr.classList.toggle('chosen', on);
      tr.classList.toggle('cursor', cursor === name);
      tr.classList.toggle('cut', !!(clipboard && clipboard.move && clipboard.paths.includes(join(path, name))));
      tr.querySelector('input').checked = on;
    }
    $('tickAll').checked = view.length > 0 && chosen.size === view.length;
    $('tickAll').indeterminate = chosen.size > 0 && chosen.size < view.length;
    const picked = selection();
    let text = view.length + (view.length === 1 ? ' item' : ' items');
    if (picked.length) {
      text += ', ' + picked.length + ' selected';
      if (picked.every(e => !e.dir || measured.has(e.name))) {
        text += ' (' + size(picked.reduce((n, e) => n + weight(e), 0)) + ')';
      }
    } else if ($('folderSizes').checked && view.length && view.every(e => !e.dir || measured.has(e.name))) {
      text += ', ' + size(view.reduce((n, e) => n + weight(e), 0));
    }
    if (free >= 0) text += '  •  ' + size(free) + ' free';
    $('status').textContent = text;
    for (const b of $('toolbar').querySelectorAll('button[data-do]')) b.disabled = !actions[b.dataset.do].can();
  }

  const selection = () => view.filter(e => chosen.has(e.name));
  const selectedPaths = () => selection().map(e => join(path, e.name));

  function rowOf(name) {
    for (const tr of $('rows').children) if (tr.dataset.name === name) return tr;
    return null;
  }

  function reveal() {
    const tr = cursor !== null && rowOf(cursor);
    if (!tr) return;
    const box = $('scroll');
    const head = box.querySelector('thead').offsetHeight;
    const frame = box.getBoundingClientRect();
    const at = tr.getBoundingClientRect();
    if (at.top < frame.top + head) box.scrollTop -= frame.top + head - at.top;
    else if (at.bottom > frame.top + box.clientHeight) box.scrollTop += at.bottom - frame.top - box.clientHeight;
  }

  /** How many items make a line: one in details view. */
  function across() {
    const all = $('rows').children;
    if (!icons || !all.length) return 1;
    let n = 1;
    while (n < all.length && all[n].offsetTop === all[0].offsetTop) n++;
    return n;
  }

  // ---- Views

  function remember(key, value) {
    try { localStorage.setItem('tvfiles.' + key, value); } catch (e) { /* Not kept, then. */ }
  }

  function recall(key) {
    try { return localStorage.getItem('tvfiles.' + key); } catch (e) { return null; }
  }

  function setView(grid) {
    icons = grid;
    remember('view', grid ? 'icons' : 'details');
    document.querySelector('#scroll table').classList.toggle('icons', grid);
    $('detailsButton').setAttribute('aria-pressed', !grid);
    $('iconsButton').setAttribute('aria-pressed', grid);
    $('iconSize').classList.toggle('hidden', !grid);
    $('sortBy').classList.toggle('hidden', !grid);
    for (const tr of $('rows').children) thumbnail(tr);
    reveal();
  }

  function setIconSize(pixels) {
    $('iconSize').value = pixels;
    if (!$('iconSize').value) $('iconSize').value = '160';
    remember('icon', $('iconSize').value);
    document.querySelector('#scroll table').style.setProperty('--cell', $('iconSize').value + 'px');
  }

  $('detailsButton').onclick = () => setView(false);
  $('iconsButton').onclick = () => setView(true);
  $('iconSize').onchange = () => setIconSize($('iconSize').value);
  $('sortBy').onchange = () => {
    const key = $('sortBy').value;
    sort = { key, down: key === 'size' || key === 'modified' };
    draw();
  };
  $('folderSizes').onchange = () => {
    remember('sizes', $('folderSizes').checked ? '1' : '');
    draw();
    measure(false);
  };
  setIconSize(recall('icon') || '160');
  $('folderSizes').checked = recall('sizes') === '1';
  icons = recall('view') === 'icons';

  function range(from, to) {
    const a = view.findIndex(e => e.name === from);
    const b = view.findIndex(e => e.name === to);
    if (a < 0 || b < 0) return [to];
    return view.slice(Math.min(a, b), Math.max(a, b) + 1).map(e => e.name);
  }

  function pick(name, event, tick) {
    if (event.shiftKey && anchor !== null) {
      if (!event.ctrlKey && !event.metaKey) chosen.clear();
      for (const n of range(anchor, name)) chosen.add(n);
    } else if (tick || event.ctrlKey || event.metaKey) {
      if (chosen.has(name)) chosen.delete(name);
      else chosen.add(name);
      anchor = name;
    } else {
      chosen = new Set([name]);
      anchor = name;
    }
    cursor = name;
    mark();
  }

  function openEntry(e) {
    const target = join(path, e.name);
    if (e.dir) go(target);
    else if (PICTURE.test(e.name)) showPicture(e.name);
    else save([target]);
  }

  $('rows').addEventListener('click', event => {
    const tr = event.target.closest('tr');
    if (!tr) return;
    pick(tr.dataset.name, event, !!event.target.closest('.tick'));
    $('scroll').focus({ preventScroll: true });
  });

  $('rows').addEventListener('dblclick', event => {
    const tr = event.target.closest('tr');
    if (!tr || event.target.closest('.tick')) return;
    const e = view.find(x => x.name === tr.dataset.name);
    if (e) openEntry(e);
  });

  $('scroll').addEventListener('click', event => {
    if (event.target.closest('tr')) return;
    chosen.clear();
    mark();
  });

  $('tickAll').onclick = () => {
    chosen = $('tickAll').checked ? new Set(view.map(e => e.name)) : new Set();
    mark();
  };

  for (const th of document.querySelectorAll('th[data-sort]')) {
    th.onclick = () => {
      sort = { key: th.dataset.sort, down: sort.key === th.dataset.sort && !sort.down };
      draw();
    };
  }

  $('filter').oninput = draw;
  $('showHidden').onchange = () => open(heading);

  // ---- Downloading

  /** Downloads one thing that need not be in the folder shown. */
  function download(where, p) {
    const a = element('a', { href: (p.kind === 'folder' ? '/api/zip?path=' : '/api/download?path=') + q(where), download: '' });
    document.body.append(a);
    a.click();
    a.remove();
    toast('Downloading ' + (p.kind === 'folder' ? 'a ZIP of ' : '') + p.name);
  }

  function save(paths) {
    if (!paths.length) return;
    const one = paths.length === 1 && view.find(e => join(path, e.name) === paths[0]);
    const url = one && !one.dir ? '/api/download?path=' + q(paths[0])
      : '/api/zip?' + paths.map(p => 'path=' + q(p)).join('&');
    if (url.length > 400000) {
      toast('That is too many items for one download. Put them in a folder and download that.');
      return;
    }
    const a = element('a', { href: url, download: '' });
    document.body.append(a);
    a.click();
    a.remove();
    toast(one && !one.dir ? 'Downloading ' + one.name : 'Downloading a ZIP of ' + count(paths));
  }

  // ---- Activity panel

  function card(title, onCancel) {
    const name = element('strong', { textContent: title, title });
    const button = element('button', { type: 'button', textContent: 'Cancel' });
    const bar = element('progress', { max: 1, value: 0 });
    const line = element('div', { className: 'line' });
    const box = element('div', { className: 'card job' }, element('div', { className: 'head' }, name, button), bar, line);
    button.onclick = onCancel;
    button.hidden = !onCancel;
    $('activity').append(box);
    return {
      progress(done, total, text) {
        if (total > 0) bar.value = Math.min(1, done / total);
        else bar.removeAttribute('value');
        line.textContent = text;
      },
      finish(text, failed) {
        bar.remove();
        line.textContent = text;
        box.classList.toggle('failed', !!failed);
        button.textContent = 'Close';
        button.hidden = false;
        button.onclick = () => box.remove();
        if (failed) return;
        box.classList.add('done');
        // Only the latest results are kept, so that they don't cover the files.
        for (const old of [...$('activity').querySelectorAll('.done')].slice(0, -2)) old.remove();
        setTimeout(() => box.remove(), 6000);
      },
      remove() { box.remove(); }
    };
  }

  const wait = ms => new Promise(r => setTimeout(r, ms));

  /** Follows work the TV is doing until it ends. Resolves with its final state. */
  async function follow(id, title) {
    let cancelled = false;
    const shown = card(title, () => {
      cancelled = true;
      api('/api/cancel', { body: { id } }).catch(complain);
    });
    let misses = 0;
    for (;;) {
      let t;
      try {
        t = await api('/api/task?id=' + q(id));
        misses = 0;
      } catch (e) {
        if (e.status || ++misses > 5) {
          shown.finish(e.message, true);
          return null;
        }
        await wait(1000);
        continue;
      }
      if (t.finished) {
        if (t.needsPassword) shown.remove();
        else if (t.error) shown.finish(t.error, !cancelled && t.error !== 'Cancelled');
        else shown.finish(t.summary || 'Done');
        refresh();
        if (storageOpen()) chart(chartFolder);
        return t;
      }
      shown.progress(t.done, t.total, t.started ? t.current || 'Working…' : 'Waiting for the TV to finish other work…');
      await wait(400);
    }
  }

  // ---- Uploading

  let uploads = [];          // Waiting and running batches.
  let sending = false;

  const uploading = () => uploads.length > 0;

  window.addEventListener('beforeunload', e => {
    if (!uploading()) return;
    e.preventDefault();
    e.returnValue = '';
  });

  /**
   * Uploads files into a folder. files: [{file, name}] where name may include folders;
   * folders: folder names to create even if nothing goes into them.
   */
  async function upload(dir, files, folders) {
    if (!files.length && !folders.length) return;
    let conflict = 'keep';
    try {
      const check = await api('/api/check', { body: { dir, names: files.map(f => f.name) } });
      let taken = new Set(check.exists);
      if (taken.size) {
        const list = check.exists.slice(0, 5).join('\n') + (taken.size > 5 ? '\n…' : '');
        const answer = await ask({
          title: taken.size === 1 ? '1 file is already there' : taken.size + ' files are already there',
          text: list,
          buttons: [
            { label: 'Skip them', value: 'skip' },
            { label: 'Keep both', value: 'keep' },
            { label: 'Replace', value: 'replace', style: 'primary' }
          ]
        });
        if (!answer) return;
        conflict = answer.value;
        // Skipped files needn't be sent at all.
        if (conflict === 'skip') files = files.filter(f => !taken.has(f.name));
      }
      const total = files.reduce((n, f) => n + f.file.size, 0);
      if (check.free >= 0 && total > check.free) {
        const answer = await ask({
          title: 'There may not be enough room',
          text: 'These files need ' + size(total) + ' and the drive has ' + size(check.free) + ' free.',
          buttons: [{ label: 'Upload anyway', value: 'go' }]
        });
        if (!answer) return;
      }
      if (folders.length) await api('/api/folders', { body: { dir, names: folders } });
    } catch (e) {
      complain(e);
      return;
    }
    if (!files.length) {
      toast(folders.length ? 'Folders created' : 'Nothing new to upload');
      refresh();
      return;
    }
    queue(dir, files, conflict);
  }

  function queue(dir, files, conflict) {
    const title = 'Upload ' + (files.length === 1 ? files[0].name : files.length + ' files') + ' to ' + folderName(dir);
    const job = {
      dir, files, conflict, stopped: false, request: null,
      cancel() {
        this.stopped = true;
        if (this.request) this.request.abort();
        if (!this.running) {
          uploads = uploads.filter(x => x !== this);
          this.shown.remove();
        }
      }
    };
    job.shown = card(title, () => job.cancel());
    job.shown.progress(0, 1, 'Waiting…');
    uploads.push(job);
    pump();
  }

  async function pump() {
    if (sending) return;
    sending = true;
    while (uploads.length) {
      const job = uploads[0];
      job.running = true;
      await run(job);
      uploads = uploads.filter(x => x !== job);
    }
    sending = false;
  }

  function put(job, item, onProgress) {
    return new Promise((resolve, reject) => {
      const x = new XMLHttpRequest();
      job.request = x;
      x.open('PUT', '/api/upload?dir=' + q(job.dir) + '&name=' + q(item.name) + '&conflict=' + job.conflict
        + '&modified=' + (item.file.lastModified || 0));
      x.setRequestHeader('X-TVFiles', '1');
      x.setRequestHeader('Content-Type', 'application/octet-stream');
      x.upload.onprogress = e => onProgress(e.loaded);
      x.onload = () => {
        let data = {};
        try { data = JSON.parse(x.responseText); } catch (e) { /* No details given. */ }
        if (x.status === 200) return resolve(data);
        const error = new Error(data.message || 'The TV refused (' + x.status + ')');
        error.status = x.status;
        reject(error);
      };
      x.onerror = () => reject(new Error('The connection to the TV failed'));
      x.onabort = () => reject(new Error('Cancelled'));
      x.send(item.file);
    });
  }

  async function run(job) {
    const total = job.files.reduce((n, f) => n + f.file.size, 0);
    let done = 0;
    let sent = 0;
    let broken = 0;
    const errors = [];
    const started = Date.now();
    let looked = started;
    for (let i = 0; i < job.files.length && !job.stopped; i++) {
      const item = job.files[i];
      const show = loaded => {
        const seconds = (Date.now() - started) / 1000;
        const speed = seconds > 1 ? '  •  ' + size(Math.round((done + loaded) / seconds)) + '/s' : '';
        job.shown.progress(done + loaded, total || 1, item.name + '\n' + (i + 1) + ' of ' + job.files.length
          + ', ' + size(done + loaded) + ' of ' + size(total) + speed);
      };
      show(0);
      try {
        await put(job, item, show);
        sent++;
        broken = 0;
      } catch (e) {
        if (job.stopped) break;
        errors.push(item.name + ': ' + e.message);
        if (e.status === 401) {
          showLogin();
          break;
        }
        // Give up when the TV can't be reached or is full, rather than failing every file.
        if (e.status === 507 || (!e.status && ++broken >= 3)) break;
      }
      done += item.file.size;
      if (Date.now() - looked > 3000 && path && within(path, job.dir)) {
        looked = Date.now();
        open(heading);
      }
    }
    job.request = null;
    const summary = sent + ' of ' + job.files.length + ' uploaded';
    if (job.stopped) job.shown.finish('Cancelled. ' + summary);
    else if (errors.length) job.shown.finish(summary + '\n' + errors.join('\n'), true);
    else job.shown.finish(summary);
    if (!$('app').classList.contains('hidden')) refresh();
  }

  function fromPicker(input) {
    const files = [...input.files].map(file => ({ file, name: file.webkitRelativePath || file.name }));
    input.value = '';
    upload(input.targetFolder || path, files, []);
  }

  $('pickFiles').onchange = () => fromPicker($('pickFiles'));
  $('pickFolder').onchange = () => fromPicker($('pickFolder'));

  function choose(input, folder) {
    input.targetFolder = folder;
    input.click();
  }

  /** Reads what was dropped from the computer, including everything inside dropped folders. */
  async function dropped(entriesDropped, plain, dir) {
    const files = [];
    const folders = [];
    const fileOf = entry => new Promise((resolve, reject) => entry.file(resolve, reject));
    const some = reader => new Promise((resolve, reject) => reader.readEntries(resolve, reject));
    async function walk(entry, prefix) {
      const name = prefix + entry.name;
      if (entry.isFile) {
        files.push({ file: await fileOf(entry), name });
        return;
      }
      const reader = entry.createReader();
      let any = false;
      for (;;) {
        // A folder is handed over in batches, ending with an empty one.
        const batch = await some(reader);
        if (!batch.length) break;
        any = true;
        for (const child of batch) await walk(child, name + '/');
      }
      if (!any) folders.push(name);
    }
    const reading = card('Reading what you dropped', null);
    reading.progress(0, 0, '');
    try {
      for (const entry of entriesDropped) await walk(entry, '');
    } catch (e) {
      reading.finish('Some of those files can\'t be read: ' + (e.message || e.name), true);
      return;
    }
    reading.remove();
    for (const file of plain) files.push({ file, name: file.name });
    upload(dir, files, folders);
  }

  // ---- Changing things

  async function newFolder(dir) {
    const answer = await ask({ title: 'New folder', input: 'New folder', buttons: [{ label: 'Create', value: 'ok', style: 'primary' }] });
    if (!answer) return;
    try {
      await api('/api/mkdir', { body: { dir, name: answer.input } });
      await (heading === dir ? open(dir, answer.input.trim()) : refresh());
    } catch (e) {
      complain(e);
    }
  }

  async function rename() {
    const e = selection()[0];
    if (!e) return;
    const folder = path;
    const answer = await ask({
      title: 'Rename', input: e.name, baseOnly: !e.dir,
      buttons: [{ label: 'Rename', value: 'ok', style: 'primary' }]
    });
    if (!answer || answer.input === e.name) return;
    try {
      await api('/api/rename', { body: { path: join(folder, e.name), name: answer.input } });
      await (heading === folder ? open(folder, answer.input.trim()) : refresh());
    } catch (error) {
      complain(error);
    }
  }

  async function remove(permanent, paths) {
    paths = paths || selectedPaths();
    if (!paths.length) return;
    if (permanent) {
      const answer = await ask({
        title: 'Delete permanently?', text: count(paths) + ' will be gone for good.',
        buttons: [{ label: 'Delete', value: 'ok', style: 'danger' }]
      });
      if (!answer) return;
    }
    try {
      const reply = await api('/api/delete', { body: { paths, permanent } });
      chosen.clear();
      follow(reply.task, permanent ? 'Delete ' + count(paths) : 'Move ' + count(paths) + ' to the TV\'s trash');
    } catch (e) {
      complain(e);
    }
  }

  async function transfer(paths, to, move) {
    // Moving something to where it already is does nothing.
    if (move) paths = paths.filter(p => dirName(p) !== to);
    if (!paths.length) return false;
    if (paths.some(p => within(to, p))) {
      toast('A folder can\'t be put inside itself');
      return false;
    }
    try {
      let conflict = 'keep';
      const elsewhere = paths.filter(p => dirName(p) !== to);
      if (elsewhere.length) {
        const check = await api('/api/check', { body: { dir: to, names: elsewhere.map(baseName) } });
        if (check.exists.length) {
          const answer = await ask({
            title: check.exists.length === 1 ? 'That name is already there' : check.exists.length + ' names are already there',
            text: check.exists.slice(0, 5).join('\n') + (check.exists.length > 5 ? '\n…' : '')
              + '\n\nReplacing applies to files. Folders with the same name are combined.',
            buttons: [
              { label: 'Skip', value: 'skip' },
              { label: 'Keep both', value: 'keep' },
              { label: 'Replace', value: 'replace', style: 'primary' }
            ]
          });
          if (!answer) return false;
          conflict = answer.value;
        }
      }
      const reply = await api('/api/transfer', { body: { paths, to, move, conflict } });
      follow(reply.task, (move ? 'Move ' : 'Copy ') + count(paths) + ' to ' + folderName(to));
      return true;
    } catch (e) {
      complain(e);
      return false;
    }
  }

  function toClipboard(move) {
    const paths = selectedPaths();
    if (!paths.length) return;
    clipboard = { paths, move };
    mark();
    toast((move ? 'Cut ' : 'Copied ') + count(paths) + '. Open a folder and paste.');
  }

  async function paste(to) {
    if (!clipboard) return;
    const held = clipboard;
    if (await transfer(held.paths, to, held.move) && held.move && clipboard === held) {
      clipboard = null;
      mark();
    }
  }

  async function extract(file, newFolder, password) {
    try {
      const reply = await api('/api/extract', { body: { path: file, newFolder, password } });
      const t = await follow(reply.task, 'Extract ' + baseName(file));
      if (t && t.needsPassword) {
        const answer = await ask({
          title: password ? 'That password didn\'t work' : 'Password needed', text: baseName(file), password: true,
          buttons: [{ label: 'Extract', value: 'ok', style: 'primary' }]
        });
        if (answer) extract(file, newFolder, answer.input);
      }
    } catch (e) {
      complain(e);
    }
  }

  async function extractSelected(newFolder) {
    for (const e of selection()) {
      if (!e.dir && ARCHIVE.test(e.name)) await extract(join(path, e.name), newFolder, null);
    }
  }

  const some = () => chosen.size > 0;
  const always = () => path !== null;
  const archives = () => selection().some(e => !e.dir && ARCHIVE.test(e.name));

  const actions = {
    up: { run: () => parent && go(parent), can: () => !!parent },
    refresh: { run: () => refresh(true), can: always },
    newFolder: { run: () => newFolder(path), can: always },
    uploadFiles: { run: () => choose($('pickFiles'), path), can: always },
    uploadFolder: { run: () => choose($('pickFolder'), path), can: always },
    download: { run: () => save(selectedPaths()), can: some },
    cut: { run: () => toClipboard(true), can: some },
    copy: { run: () => toClipboard(false), can: some },
    paste: { run: () => paste(path), can: () => !!clipboard && path !== null },
    rename: { run: rename, can: () => chosen.size === 1 },
    extract: { run: () => extractSelected(true), can: archives },
    delete: { run: () => remove(false), can: some }
  };

  $('toolbar').addEventListener('click', event => {
    const b = event.target.closest('button[data-do]');
    if (b && actions[b.dataset.do].can()) actions[b.dataset.do].run();
  });

  // ---- Storage chart

  const COLOURS = ['#4c8dff', '#63d68a', '#f2c55c', '#e07bd0', '#4fd0d6',
    '#f08a4b', '#a48bff', '#c7d85a', '#ef6f7a', '#8fb8e8'];
  const SPECIAL = { trash: '#e5483c', system: '#5a6274', free: '#2c323f' };
  const MOST_PARTS = 200;

  let chartFolder = null;
  let chartData = null;
  let chartTypes = false;
  let charting = 0;          // Only the newest measurement is shown.

  const storageOpen = () => !$('storage').classList.contains('hidden');

  function closeStorage() {
    charting++;
    $('storage').classList.add('hidden');
  }

  /** Shows what a folder or drive is made of, once the TV has measured it. */
  async function chart(folder, fresh) {
    const mine = ++charting;
    const again = folder === chartFolder && chartData;
    chartFolder = folder;
    $('storage').classList.remove('hidden');
    $('storageTitle').textContent = rootOf(folder) && rootOf(folder).path === folder
      ? folderName(folder) : folder;
    $('storageUp').disabled = !rootOf(folder) || rootOf(folder).path === folder;
    if (!again) {
      chartData = null;
      drawChart();
    }
    for (let first = true; ; first = false) {
      let data;
      try {
        data = await api('/api/usage?path=' + q(folder) + (first && fresh ? '&fresh=1' : ''));
      } catch (e) {
        if (mine !== charting) return;
        $('storageNote').textContent = e.message;
        return;
      }
      if (mine !== charting) return;
      if (data.done) {
        chartData = data;
        drawChart();
        return;
      }
      $('storageNote').textContent = 'Measuring… ' + items(data.looked) + ' looked at';
      await wait(600);
    }
  }

  /** A circle, or part of one: the share between two fractions of a turn. */
  function arc(from, share, colour) {
    const c = document.createElementNS('http://www.w3.org/2000/svg', 'circle');
    const round = 2 * Math.PI * 80;
    c.setAttribute('cx', 100);
    c.setAttribute('cy', 100);
    c.setAttribute('r', 80);
    c.setAttribute('stroke', colour);
    c.setAttribute('stroke-dasharray', Math.max(0.5, share * round - (share > 0.01 ? 1 : 0)) + ' ' + round);
    c.setAttribute('transform', 'rotate(' + (from * 360 - 90) + ' 100 100)');
    return c;
  }

  function dot(colour) {
    const ns = 'http://www.w3.org/2000/svg';
    const svg = document.createElementNS(ns, 'svg');
    svg.setAttribute('viewBox', '0 0 14 14');
    const c = document.createElementNS(ns, 'circle');
    c.setAttribute('cx', 7);
    c.setAttribute('cy', 7);
    c.setAttribute('r', 6);
    c.setAttribute('fill', colour);
    c.setAttribute('stroke', '#9aa2ae');
    c.setAttribute('stroke-width', colour === SPECIAL.free ? 1 : 0);
    svg.append(c);
    return svg;
  }

  function drawChart() {
    const data = chartData;
    $('ring').replaceChildren();
    $('parts').replaceChildren();
    $('storageMode').textContent = chartTypes ? 'By folder' : 'By type';
    $('ringTotal').textContent = data ? size(data.bytes) : '…';
    $('ringCaption').textContent = data ? items(data.items) : 'Measuring';
    if (!data) {
      $('storageNote').textContent = 'Measuring…';
      return;
    }
    const whole = data.parts.filter(p => p.kind === 'system' || p.kind === 'free');
    const rows = chartTypes
      ? data.types.map(t => ({ name: t.name, kind: 'type', bytes: t.bytes })).sort((a, b) => b.bytes - a.bytes).concat(whole)
      : data.parts;
    const sum = rows.reduce((n, p) => n + p.bytes, 0);
    const slices = [];
    let ordinary = 0;
    let smaller = 0;
    let hidden = 0;
    for (const p of rows) {
      const special = SPECIAL[p.kind];
      const colour = special || COLOURS[ordinary] || '#7a8294';
      let row = null;
      if (special || ordinary < MOST_PARTS) row = partRow(p, colour, sum);
      else hidden++;
      if (!special && ordinary++ >= COLOURS.length) smaller += p.bytes;
      else if (p.bytes > 0) slices.push({ bytes: p.bytes, colour, row, name: p.name });
    }
    if (smaller > 0) {
      const at = slices.findIndex(s => Object.values(SPECIAL).includes(s.colour));
      slices.splice(at < 0 ? slices.length : at, 0, { bytes: smaller, colour: '#7a8294', row: null, name: 'Smaller items' });
    }
    let from = 0;
    for (const s of slices) {
      const share = s.bytes / sum;
      const c = arc(from, share, s.colour);
      from += share;
      const title = document.createElementNS('http://www.w3.org/2000/svg', 'title');
      title.textContent = s.name + ': ' + size(s.bytes);
      c.append(title);
      const light = on => {
        c.classList.toggle('lit', on);
        if (s.row) s.row.classList.toggle('lit', on);
        $('ringTotal').textContent = size(on ? s.bytes : data.bytes);
        $('ringCaption').textContent = on ? s.name : items(data.items);
      };
      for (const target of [c, s.row]) {
        if (!target) continue;
        target.addEventListener('mouseenter', () => light(true));
        target.addEventListener('mouseleave', () => light(false));
      }
      if (s.row) c.addEventListener('click', () => s.row.click());
      $('ring').append(c);
    }
    if (!slices.length) $('ring').append(arc(0, 1, '#333842'));
    if (!rows.length) $('parts').append(element('p', { className: 'note', textContent: 'This folder is empty' }));
    $('storageNote').textContent = 'Click a folder to look inside. Right-click, or use ⋯, to find or delete things.'
      + (data.unreadable ? ' Some protected folders can\'t be read.' : '')
      + (hidden ? ' ' + items(hidden) + ' smaller ones aren\'t listed.' : '');
  }

  function partRow(p, colour, sum) {
    const real = p.kind === 'folder' || p.kind === 'file';
    const share = sum > 0 ? 100 * p.bytes / sum : 0;
    const more = element('span', { className: 'go', textContent: real ? '⋯' : '' });
    const row = element('button', { type: 'button', className: 'part', title: p.name },
      dot(colour),
      element('span', { className: 'words' }, p.name,
        p.kind === 'folder' || p.kind === 'trash' ? element('small', { textContent: 'Folder · ' + items(p.items) }) : null),
      element('span', { className: 'right', textContent: size(p.bytes) }),
      element('span', { className: 'share', textContent: share > 0 && share < 0.1 ? '<0.1%' : share.toFixed(1) + '%' }),
      more);
    const where = real ? join(chartData.path, p.name) : null;
    const options = (x, y) => {
      const show = () => {
        const folder = chartData.path;
        // Hidden things are only listed when hidden files are shown.
        if (p.name.startsWith('.')) $('showHidden').checked = true;
        closeStorage();
        open(folder, p.name);
      };
      const list = [];
      if (p.kind === 'folder') list.push(['Look inside', () => chart(where)]);
      list.push(['Show in files', show], ['Download', () => download(where, p)], null,
        ['Move to the TV\'s trash', () => remove(false, [where])],
        ['Delete permanently', () => remove(true, [where])]);
      showMenu(x, y, list);
    };
    row.onclick = event => {
      if (real && (event.target === more || p.kind === 'file')) {
        const at = more.getBoundingClientRect();
        options(at.right, at.bottom);
      } else if (p.kind === 'folder') chart(where);
      else if (p.kind === 'trash') toast('Open the Trash on the TV to restore or empty it.');
      else if (p.kind === 'system') toast('Apps, their data and Android itself can\'t be looked into from here. Manage apps in the TV\'s Settings.');
    };
    row.oncontextmenu = event => {
      event.preventDefault();
      if (real) options(event.clientX, event.clientY);
    };
    $('parts').append(row);
    return row;
  }

  $('storageButton').onclick = () => {
    if (path === null) return;
    chartFolder = null;
    chart(path);
    $('storageClose').focus();
  };
  $('storageClose').onclick = closeStorage;
  $('storageUp').onclick = () => chart(dirName(chartFolder));
  $('storageAgain').onclick = () => {
    chartData = null;
    drawChart();
    chart(chartFolder, true);
  };
  $('storageMode').onclick = () => {
    chartTypes = !chartTypes;
    drawChart();
  };
  $('storageShow').onclick = () => {
    const folder = chartFolder;
    closeStorage();
    go(folder);
  };

  // ---- Right-click menu

  function closeMenu() { $('menu').classList.add('hidden'); }

  function showMenu(x, y, items) {
    const menu = $('menu');
    menu.replaceChildren(...items.map(item => {
      if (!item) return element('hr');
      const [label, run, key, off] = item;
      const b = element('button', { type: 'button', disabled: !!off },
        element('span', { textContent: label }), element('small', { textContent: key || '' }));
      b.onclick = () => { closeMenu(); run(); };
      return b;
    }));
    menu.classList.remove('hidden');
    menu.style.left = Math.max(0, Math.min(x, innerWidth - menu.offsetWidth - 4)) + 'px';
    menu.style.top = Math.max(0, Math.min(y, innerHeight - menu.offsetHeight - 4)) + 'px';
  }

  $('scroll').addEventListener('contextmenu', event => {
    event.preventDefault();
    const tr = event.target.closest('#rows tr');
    if (tr) {
      const name = tr.dataset.name;
      if (!chosen.has(name)) pick(name, {}, false);
      const picked = selection();
      const one = picked.length === 1 ? picked[0] : null;
      const items = [];
      if (one) items.push([one.dir ? 'Open' : PICTURE.test(one.name) ? 'View' : 'Download', () => openEntry(one), 'Enter']);
      if (!one || one.dir || PICTURE.test(one.name)) {
        items.push([one && !one.dir ? 'Download' : 'Download as ZIP', () => save(selectedPaths())]);
      }
      if (archives()) {
        items.push(null, ['Extract to new folder', () => extractSelected(true)], ['Extract here', () => extractSelected(false)]);
      }
      items.push(null, ['Cut', () => toClipboard(true), 'Ctrl+X'], ['Copy', () => toClipboard(false), 'Ctrl+C']);
      if (one && one.dir) items.push(['Paste into folder', () => paste(join(path, one.name)), '', !clipboard]);
      items.push(null,
        ['Rename', rename, 'F2', !one],
        ['Delete', () => remove(false), 'Del'],
        ['Delete permanently', () => remove(true), 'Shift+Del']);
      showMenu(event.clientX, event.clientY, items);
    } else {
      chosen.clear();
      mark();
      showMenu(event.clientX, event.clientY, [
        ['New folder', () => newFolder(path)],
        ['Upload files', () => choose($('pickFiles'), path)],
        ['Upload folder', () => choose($('pickFolder'), path)],
        null,
        ['Paste', () => paste(path), 'Ctrl+V', !clipboard],
        ['Select all', selectAll, 'Ctrl+A'],
        ['Refresh', refresh, 'F5']
      ]);
    }
  });

  document.addEventListener('mousedown', e => { if (!e.target.closest('#menu')) closeMenu(); });
  window.addEventListener('blur', closeMenu);
  window.addEventListener('resize', closeMenu);
  $('scroll').addEventListener('scroll', closeMenu);

  // ---- Dragging

  let marked = null;

  function unmark() {
    if (marked) marked.classList.remove('drop');
    marked = null;
    $('dropHint').classList.add('hidden');
  }

  /** Where a drag is pointing: the folder and the thing to highlight. */
  function target(event, fromComputer) {
    if (!event.target.closest) return null;
    const over = event.target.closest('[data-folder]');
    if (over) return { folder: over.dataset.folder, show: over };
    // Files from the computer may also be dropped anywhere on the open folder.
    if (fromComputer && path && event.target.closest('#main')) return { folder: path, show: $('scroll') };
    return null;
  }

  function dragging(event) {
    const types = event.dataTransfer.types;
    const inside = types.includes(DRAG);
    const computer = !inside && types.includes('Files');
    if (!inside && !computer) return;
    event.preventDefault();
    let t = $('app').classList.contains('hidden') || dialogOpen() ? null : target(event, computer);
    const copy = event.ctrlKey || event.altKey;
    if (t && inside && dragged) {
      if (dragged.some(p => within(t.folder, p)) || (!copy && dragged.every(p => dirName(p) === t.folder))) t = null;
    }
    if (!t || marked !== t.show) unmark();
    if (!t) {
      event.dataTransfer.dropEffect = 'none';
      return;
    }
    event.dataTransfer.dropEffect = computer || copy ? 'copy' : 'move';
    marked = t.show;
    marked.classList.add('drop');
    const where = t.folder === path ? 'this folder' : folderName(t.folder);
    $('dropHint').textContent = (computer ? 'Upload to ' : copy ? 'Copy to ' : 'Move to ') + where;
    $('dropHint').classList.remove('hidden');
  }

  document.addEventListener('dragenter', dragging);
  document.addEventListener('dragover', dragging);
  document.addEventListener('dragleave', e => { if (!e.relatedTarget) unmark(); });

  document.addEventListener('drop', event => {
    const data = event.dataTransfer;
    const inside = data.types.includes(DRAG);
    const computer = !inside && data.types.includes('Files');
    if (!inside && !computer) return;
    event.preventDefault();
    const t = $('app').classList.contains('hidden') || dialogOpen() ? null : target(event, computer);
    unmark();
    if (!t) return;
    if (inside) {
      let paths;
      try { paths = JSON.parse(data.getData(DRAG)); } catch (e) { return; }
      transfer(paths, t.folder, !(event.ctrlKey || event.altKey));
      return;
    }
    // These must be collected now: the browser forgets them once this handler returns.
    const found = [];
    const plain = [];
    for (const item of data.items) {
      if (item.kind !== 'file') continue;
      const entry = item.webkitGetAsEntry && item.webkitGetAsEntry();
      if (entry) found.push(entry);
      else if (item.getAsFile()) plain.push(item.getAsFile());
    }
    if (!found.length && !plain.length) plain.push(...data.files);
    dropped(found, plain, t.folder);
  });

  $('rows').addEventListener('dragstart', event => {
    const tr = event.target.closest('tr');
    if (!tr) return;
    const name = tr.dataset.name;
    if (!chosen.has(name)) pick(name, {}, false);
    dragged = selectedPaths();
    event.dataTransfer.setData(DRAG, JSON.stringify(dragged));
    event.dataTransfer.effectAllowed = 'copyMove';
    if (dragged.length > 1) {
      const ghost = element('div', { className: 'card job', textContent: dragged.length + ' items' });
      ghost.style.position = 'fixed';
      ghost.style.left = '-1000px';
      document.body.append(ghost);
      event.dataTransfer.setDragImage(ghost, 0, 0);
      setTimeout(() => ghost.remove(), 0);
    }
  });

  document.addEventListener('dragend', () => {
    dragged = null;
    unmark();
  });

  // ---- Pictures

  let picture = null;

  function showPicture(name) {
    picture = name;
    $('viewerName').textContent = name;
    $('viewerImage').src = '/api/download?inline=1&path=' + q(join(path, name));
    $('viewer').classList.remove('hidden');
  }

  function closeViewer() {
    picture = null;
    $('viewer').classList.add('hidden');
    $('viewerImage').removeAttribute('src');
  }

  function step(by) {
    const all = view.filter(e => !e.dir && PICTURE.test(e.name));
    const i = all.findIndex(e => e.name === picture);
    if (i >= 0) showPicture(all[(i + by + all.length) % all.length].name);
  }

  $('viewerClose').onclick = closeViewer;
  $('viewerPrevious').onclick = () => step(-1);
  $('viewerNext').onclick = () => step(1);
  $('viewerDownload').onclick = () => save([join(path, picture)]);

  // ---- Keys

  function selectAll() {
    chosen = new Set(view.map(e => e.name));
    mark();
  }

  document.addEventListener('keydown', event => {
    if ($('app').classList.contains('hidden')) return;
    if (event.key === 'Escape') {
      if (dialogOpen()) closeDialog(null);
      else if (!$('menu').classList.contains('hidden')) closeMenu();
      else if (storageOpen()) closeStorage();
      else if (picture !== null) closeViewer();
      else if (event.target === $('filter')) {
        $('filter').value = '';
        draw();
        $('scroll').focus();
      } else {
        chosen.clear();
        mark();
      }
      return;
    }
    if (dialogOpen()) return;
    // Keys must not reach the files hidden behind the chart.
    if (storageOpen()) {
      if (event.key === 'Backspace' && !$('storageUp').disabled) {
        event.preventDefault();
        $('storageUp').click();
      }
      return;
    }
    if (picture !== null) {
      if (event.key === 'ArrowLeft') step(-1);
      if (event.key === 'ArrowRight') step(1);
      return;
    }
    const field = event.target.tagName;
    if ((field === 'INPUT' && event.target.type !== 'checkbox') || field === 'TEXTAREA') return;
    // Buttons keep their own use of Enter and space.
    if (field === 'BUTTON' && (event.key === 'Enter' || event.key === ' ')) return;
    const control = event.ctrlKey || event.metaKey;
    const key = event.key.length === 1 ? event.key.toLowerCase() : event.key;
    let used = true;
    if (control && key === 'a') selectAll();
    else if (control && key === 'x') toClipboard(true);
    else if (control && key === 'c') toClipboard(false);
    else if (control && key === 'v') paste(path);
    else if (key === 'F5' && !control) refresh(true);
    else if (control) used = false;
    else if (key === 'Delete') remove(event.shiftKey);
    else if (key === 'F2') { if (chosen.size === 1) rename(); }
    else if (key === 'Backspace') actions.up.run();
    else if (key === 'Enter') {
      const e = view.find(x => x.name === cursor) || selection()[0];
      if (e) openEntry(e);
    } else if (key === ' ' && cursor !== null && field !== 'INPUT') pick(cursor, {}, true);
    else if ((['ArrowDown', 'ArrowUp', 'Home', 'End', 'PageDown', 'PageUp'].includes(key)
        || (icons && (key === 'ArrowLeft' || key === 'ArrowRight'))) && view.length) {
      let i = view.findIndex(e => e.name === cursor);
      const line = across();
      const page = line * (icons ? 4 : 15);
      if (key === 'Home') i = 0;
      else if (key === 'End') i = view.length - 1;
      else if (i < 0) i = 0;
      else i += { ArrowDown: line, ArrowUp: -line, ArrowLeft: -1, ArrowRight: 1, PageDown: page, PageUp: -page }[key];
      i = Math.max(0, Math.min(view.length - 1, i));
      pick(view[i].name, { shiftKey: event.shiftKey }, false);
      reveal();
    } else used = false;
    if (used) event.preventDefault();
  });

  // Files may have changed on the TV while another window was in front.
  window.addEventListener('focus', () => {
    if (!$('app').classList.contains('hidden') && !dialogOpen() && !uploading()) refresh();
  });

  // ---- Start

  setView(icons);

  (async function () {
    try {
      const state = await api('/api/state');
      document.title = 'TV Files – ' + state.name;
      $('title').textContent = 'TV Files – ' + state.name;
      $('loginName').textContent = state.name;
      if (state.signedIn) await showApp();
      else showLogin();
    } catch (e) {
      showLogin();
      $('loginError').textContent = e.message;
    }
  })();
})();
